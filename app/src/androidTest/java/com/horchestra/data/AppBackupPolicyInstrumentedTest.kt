package com.horchestra.data

import android.content.Context
import android.content.pm.ApplicationInfo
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
    fun backupIncludesUserPreferencesButExcludesDeviceBoundSecretsAndModelFiles() {
        assertTrue("App backup must be enabled",
            (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0)

        val expected = setOf(
            "database:h-orchestra.db",
            "file:datastore/",
            "file:chat-library/",
            "file:gigachat-root-ca.cer",
            "sharedpref:orchestration_settings.xml",
            "sharedpref:chat_workspace_state.xml",
            "sharedpref:embedding_model_settings.xml"
        )
        val forbidden = setOf("sharedpref:horchestra_secrets.xml", "file:embedding-models/")

        assertPolicy(R.xml.backup_rules, null, expected, forbidden)
        assertPolicy(R.xml.data_extraction_rules, "cloud-backup", expected, forbidden)
        assertPolicy(R.xml.data_extraction_rules, "device-transfer", expected, forbidden)
    }

    private fun assertPolicy(resourceId: Int, parentTag: String?, expected: Set<String>, forbidden: Set<String>) {
        val actual = readIncludes(resourceId, parentTag)
        assertTrue("Backup policy ($parentTag) misses: " + (expected - actual), actual.containsAll(expected))
        assertTrue("Backup policy ($parentTag) includes forbidden paths: " + (forbidden intersect actual),
            (forbidden intersect actual).isEmpty())
    }

    private fun readIncludes(resourceId: Int, parentTag: String?): Set<String> {
        val parser = context.resources.getXml(resourceId)
        val includes = mutableSetOf<String>()
        var insideParent = parentTag == null
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    if (parser.name == parentTag) insideParent = true
                    if (insideParent && parser.name == "include") {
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
