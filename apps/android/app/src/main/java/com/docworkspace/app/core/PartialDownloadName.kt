package com.docworkspace.app.core

/** Display naming for hidden download staging files without exposing internal file ids. */
object PartialDownloadName {
    fun displayName(encodedPartName: String): String {
        val rawName = encodedPartName.removePrefix(".").removeSuffix(".part")
        return if (rawName.length > 37 && rawName[36] == '-') {
            rawName.substring(37)
        } else {
            rawName
        }
    }
}
