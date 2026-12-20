package com.devstdio.plist

import com.devstdio.plist.inspection.PlistKnownKeyTypeInspection
import com.devstdio.plist.inspection.PlistStructureInspection
import com.devstdio.plist.xml.PlistUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class PlistSupportTest : BasePlatformTestCase() {
    private fun plist(body: String) = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
$body
</dict>
</plist>
"""

    private fun highlights(name: String, body: String): List<String> {
        myFixture.enableInspections(PlistStructureInspection::class.java, PlistKnownKeyTypeInspection::class.java)
        myFixture.configureByText(name, plist(body))
        return myFixture.doHighlighting().mapNotNull { it.description }
    }

    fun testRecognizesPlistFiles() {
        myFixture.configureByText("Info.plist", plist("<key>a</key><string>b</string>"))
        assertTrue(PlistUtil.isPlist(myFixture.file))
        myFixture.configureByText("App.entitlements", plist("<key>a</key><true/>"))
        assertTrue(PlistUtil.isPlist(myFixture.file))
    }

    fun testCleanFileHasNoProblems() {
        val problems = highlights("Info.plist", "<key>CFBundleName</key><string>x</string><key>UIRequiresFullScreen</key><true/>")
        assertEmpty(problems)
    }

    fun testDuplicateKey() {
        val problems = highlights("Info.plist", "<key>a</key><string>1</string><key>a</key><string>2</string>")
        assertTrue(problems.toString(), problems.any { it.contains("Duplicate key 'a'") })
    }

    fun testKeyWithoutValue() {
        val problems = highlights("Info.plist", "<key>a</key><key>b</key><string>x</string>")
        assertTrue(problems.toString(), problems.any { it.contains("Key 'a' has no value") })
    }

    fun testInvalidScalars() {
        val problems = highlights("Info.plist", "<key>a</key><integer>abc</integer><key>b</key><date>yesterday</date>")
        assertTrue(problems.toString(), problems.any { it.contains("Invalid integer") })
        assertTrue(problems.toString(), problems.any { it.contains("Invalid date") })
    }

    fun testKnownKeyTypeMismatch() {
        val problems = highlights("Info.plist", "<key>UIRequiresFullScreen</key><string>yes</string>")
        assertTrue(problems.toString(), problems.any { it.contains("expects a boolean") })
    }

    fun testKeyCompletionInsertsValueTemplate() {
        myFixture.configureByText("Info.plist", plist("<key>CFBundleNam<caret></key>"))
        val items = myFixture.completeBasic()
        val chosen = items?.firstOrNull { it.lookupString == "CFBundleName" }
        if (chosen != null) {
            myFixture.lookup.currentItem = chosen
            myFixture.finishLookup(com.intellij.codeInsight.lookup.Lookup.NORMAL_SELECT_CHAR)
        }
        val text = myFixture.editor.document.text
        assertTrue(text, text.contains("<key>CFBundleName</key>"))
        assertTrue(text, text.contains("<string></string>"))
    }

    fun testEntitlementValueCompletion() {
        myFixture.configureByText(
            "App.entitlements",
            plist("<key>aps-environment</key>\n<string>prod<caret></string>"),
        )
        myFixture.completeBasic()
        assertTrue(myFixture.editor.document.text.contains("<string>production</string>"))
    }
}
