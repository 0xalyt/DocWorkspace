package com.docworkspace.app.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri

/** Small platform bridge for remote-access setup. Detection is evidence only; Android does not reveal which account a VPN uses. */
object RemotePhoneAccess {
    const val TAILSCALE_PACKAGE = "com.tailscale.ipn"
    const val TAILSCALE_PLAY_URL = "https://play.google.com/store/apps/details?id=$TAILSCALE_PACKAGE"

    fun detect(context: Context): RemotePhoneFacts = RemotePhoneFacts(
        tailscaleInstalled = isTailscaleInstalled(context),
        vpnActive = isVpnActive(context),
    )

    fun isTailscaleInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(TAILSCALE_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** True when any current network uses the VPN transport. It does not prove Tailscale, the right tailnet, or PC reachability. */
    fun isVpnActive(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    fun openTailscale(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(TAILSCALE_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun openTailscaleInstall(context: Context): Boolean {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$TAILSCALE_PACKAGE"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(market) }.isSuccess) return true
        val web = Intent(Intent.ACTION_VIEW, Uri.parse(TAILSCALE_PLAY_URL))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(web) }.isSuccess
    }
}
