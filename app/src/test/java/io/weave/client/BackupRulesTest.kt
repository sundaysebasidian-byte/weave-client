package io.weave.client

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class BackupRulesTest {
    @Test fun allStorageDomainsExcludedForLegacyCloudAndDeviceTransfer() {
        val res = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first(File::isDirectory)
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val expected = setOf("root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref")
        fun checkSection(section: Element) {
            val children = section.childNodes
            val excluded = (0 until children.length).mapNotNull { children.item(it) as? Element }.map {
                assertEquals("exclude", it.tagName)
                assertEquals(".", it.getAttribute("path"))
                it.getAttribute("domain")
            }
            assertEquals(section.tagName, expected, excluded.toSet())
        }
        val legacy = parser.parse(File(res, "backup_rules.xml")).documentElement
        assertEquals("full-backup-content", legacy.tagName)
        checkSection(legacy)
        val rules = parser.parse(File(res, "data_extraction_rules.xml"))
        for (name in listOf("cloud-backup", "device-transfer")) {
            val sections = rules.getElementsByTagName(name)
            assertEquals(1, sections.length)
            checkSection(sections.item(0) as Element)
        }
    }
}
