package com.horchestra.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.horchestra.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class AppBackupPolicyInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun appAllowsBackupAndIncludesPersistentUserDataDomains() {
        assertTrue(
            "App backup must be enabled so a reinstall/device transfer can retain Room metadata",
            (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        )

        val expected = setOf(
            "database:h-orchestra.db",
            "file:datastore/",
            "file:chat-library/",
            "file:gigachat-root-ca.cer"
        )

        assertTrue(
            "Legacy full-backup rules omit persistent app data",
            expected.all { it in readIncludes(R.xml.backup_rules, "include") } &&
                "sharedpref:horchestra_secrets.xml" !in readIncludes(R.xml.backup_rules, "include")
        )
        assertTrue(
            "Android 12+ cloud-backup rules omit persistent app data",
            expected.all { it in readIncludes(R.xml.data_extraction_rules, "include", "cloud-backup") } &&
                "sharedpref:horchestra_secrets.xml" !in readIncludes(R.xml.data_extraction_rules, "include", "cloud-backup")
        )
        assertTrue(
            "Android device-transfer rules omit persistent app data",
            expected.all { it in readIncludes(R.xml.data_extraction_rules, "include", "device-transfer") } &&
                "sharedpref:horchestra_secrets.xml" !in readIncludes(R.xml.data_extraction_rules, "include", "device-transfer")
        )
    }

    private fun readIncludes(
        resourceId: Int,
        includeTag: String,
        parentTag: String? = null
    ): Set<String> {
        val parser = context.resources.getXml(resourceId)
        val includes = mutableSetOf<String>()
        var insideParent = parentTag == null
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    if (parser.name == parentTag) insideParent = true
                    if (insideParent && parser.name == includeTag) {
                        val domain = parser.getAttributeValue(null, "domain")
                        val path = parser.getAttributeValue(null, "path")
                        if (domain != null && path != null) includes += "$domain:$path"
                    }
                } else if (event == XmlPullParser.END_TAG && parser.name == parentTag) {
                    insideParent = false
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }
        return includes
    }
}
