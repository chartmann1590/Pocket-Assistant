package com.charles.pocketassistant

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Round 5b defect 1 regression test: assert that locales_config.xml exists and declares
 * en + es. A test that cannot fail when the file is deleted does not count — this one will.
 */
class LocaleConfigTest {

    @Test
    fun `locales_config_xml exists in res`() {
        val resDir = File("src/main/res/xml")
        val localeConfigFile = File(resDir, "locales_config.xml")
        
        assertTrue(
            "locales_config.xml must exist at app/src/main/res/xml/locales_config.xml " +
                "(required for Android per-app language settings, checklist D)",
            localeConfigFile.exists()
        )
    }

    @Test
    fun `locales_config_xml declares en and es`() {
        val localeConfigFile = File("src/main/res/xml/locales_config.xml")
        assertTrue("locales_config.xml must exist", localeConfigFile.exists())
        
        val content = localeConfigFile.readText()
        
        assertTrue(
            "locales_config.xml must declare English (en)",
            content.contains("android:name=\"en\"") || content.contains("android:name='en'")
        )
        assertTrue(
            "locales_config.xml must declare Spanish (es)",
            content.contains("android:name=\"es\"") || content.contains("android:name='es'")
        )
    }

    @Test
    fun `AndroidManifest references localeConfig`() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
        
        val content = manifestFile.readText()
        assertTrue(
            "AndroidManifest.xml must reference android:localeConfig=@xml/locales_config " +
                "(required for Android per-app language settings)",
            content.contains("android:localeConfig") && content.contains("@xml/locales_config")
        )
    }
}
