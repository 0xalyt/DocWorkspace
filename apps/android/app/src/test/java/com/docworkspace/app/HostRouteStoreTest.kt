package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.data.HostRouteStore
import com.docworkspace.app.net.HealthDto
import com.docworkspace.app.data.RemoteAccessStore
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Route-list storage must remove dead addresses without erasing trustworthy fallbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostRouteStoreTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: Repository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = Repository(context, db, FileStore(context), SecureStore(context), tokenForHost = { "test-token" })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun saveHost(
        routes: List<String>,
        base: String = routes.first(),
        hidden: List<String> = emptyList(),
        manual: List<String> = emptyList(),
    ) {
        db.hostDao().insert(
            HostEntity(
                id = "host",
                name = "PC",
                baseUrl = base,
                routes = routes.joinToString("|"),
                routeMeta = HostAddress.encodeRouteMeta(mapOf(routes.last() to "wg0")),
                hiddenRoutes = hidden.joinToString("|"),
                manualRoutes = manual.joinToString("|"),
                fingerprint = "a".repeat(64),
                pairedAt = 1,
            ),
        )
    }

    @Test
    fun removingAFallbackKeepsTheOtherRoutesAndDropsItsMetadata() = runBlocking {
        val lan = "https://lan.example:47821"
        val overlay = "https://10.8.0.2:47821"
        saveHost(listOf(lan, overlay))

        val removed = repo.removeHostRoute(overlay)

        assertTrue(removed.isSuccess)
        val host = db.hostDao().first()!!
        assertEquals(listOf(lan), HostAddress.routes(host.baseUrl, host.routes))
        assertEquals(emptyMap<String, String>(), HostAddress.decodeRouteMeta(host.routeMeta))
        assertEquals(listOf(overlay), HostAddress.routeList(host.hiddenRoutes))
        assertEquals(emptyList<String>(), HostAddress.routeList(host.manualRoutes))
    }

    @Test
    fun removingThePrimaryPromotesTheNextSavedRoute() = runBlocking {
        val lan = "https://lan.example:47821"
        val overlay = "https://garv-pc.tailnet.ts.net:47821"
        saveHost(listOf(lan, overlay), base = lan)

        val removed = repo.removeHostRoute(lan)

        assertTrue(removed.isSuccess)
        val host = db.hostDao().first()!!
        assertEquals(overlay, host.baseUrl)
        assertEquals(listOf(overlay), HostAddress.routes(host.baseUrl, host.routes))
    }

    @Test
    fun anUnreachableButWellFormedRouteIsSavedAsNotVerified() = runBlocking {
        val lan = "https://lan.example:47821"
        saveHost(listOf(lan))

        val added = repo.addHostRoute("127.0.0.1:1")

        assertTrue(added.isSuccess)
        assertEquals(false, added.getOrNull()?.verified)
        val host = db.hostDao().first()!!
        assertEquals(lan, host.baseUrl)
        assertEquals(
            listOf(lan, "https://127.0.0.1:1"),
            HostAddress.routes(host.baseUrl, host.routes),
        )
        assertEquals(listOf("https://127.0.0.1:1"), HostAddress.routeList(host.manualRoutes))
    }

    @Test
    fun aMalformedRouteIsNotSaved() = runBlocking {
        val lan = "https://lan.example:47821"
        saveHost(listOf(lan))

        val added = repo.addHostRoute("http://insecure.example:47821")

        assertTrue(added.isFailure)
        assertEquals(listOf(lan), HostAddress.routes(db.hostDao().first()!!.baseUrl, db.hostDao().first()!!.routes))
    }

    @Test
    fun observedRoutesPreserveManualRoutesAndDoNotResurrectHiddenRoutes() = runBlocking {
        val lan = "https://lan.example:47821"
        val manual = "https://garv-pc.tailnet.ts.net:47821"
        val hidden = "https://dead.example:47821"
        saveHost(listOf(lan, manual), hidden = listOf(hidden), manual = listOf(manual))
        val health = HealthDto(urlsRaw = listOf(lan, hidden))

        HostRouteStore.persistObservedRoutes(db, lan, health)

        val host = db.hostDao().first()!!
        assertEquals(listOf(lan, manual), HostAddress.routes(host.baseUrl, host.routes))
        assertEquals(listOf(hidden), HostAddress.routeList(host.hiddenRoutes))
        assertEquals(listOf(manual), HostAddress.routeList(host.manualRoutes))
    }

    @Test
    fun anAnsweringFallbackBecomesThePrimaryRoute() = runBlocking {
        val stale = "https://stale.example:47821"
        val answering = "https://answering.example:47821"
        saveHost(listOf(stale, answering), base = stale)

        HostRouteStore.persistObservedRoutes(
            db,
            answering,
            HealthDto(urlsRaw = listOf(stale, answering)),
        )

        val host = db.hostDao().first()!!
        assertEquals(answering, host.baseUrl)
        assertEquals(listOf(answering, stale), HostAddress.routes(host.baseUrl, host.routes))
    }

    @Test
    fun theLastRouteCannotBeRemoved() = runBlocking {
        val lan = "https://lan.example:47821"
        saveHost(listOf(lan))

        val removed = repo.removeHostRoute(lan)

        assertTrue(removed.isFailure)
        assertEquals(lan, db.hostDao().first()!!.baseUrl)
    }

    @Test
    fun checkingAnUnreachablePrivateRouteIsTruthfulAndDoesNotCreateProof() = runBlocking {
        val lan = "https://lan.example:47821"
        saveHost(listOf(lan))
        val overlay = "https://garv-pc.tailnet.ts.net:47821"

        val result = repo.testHostRoute(overlay)

        assertTrue(result.isSuccess)
        val test = result.getOrThrow()
        assertEquals(false, test.verified)
        assertEquals(true, test.privateNetwork)
        assertTrue(test.detail.orEmpty().contains("No answer"))
        assertEquals(null, repo.remoteAccessProof())
    }

    @Test
    fun removingTheProvenRouteClearsItsRemoteAccessProof() = runBlocking {
        val lan = "https://lan.example:47821"
        val overlay = "https://garv-pc.tailnet.ts.net:47821"
        saveHost(listOf(lan, overlay))
        RemoteAccessStore(context).record("host", overlay, at = 99)

        val removed = repo.removeHostRoute(overlay)

        assertTrue(removed.isSuccess)
        assertEquals(null, repo.remoteAccessProof())
    }

}
