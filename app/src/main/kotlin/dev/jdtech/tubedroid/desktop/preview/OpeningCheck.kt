package dev.jdtech.tubedroid.desktop.preview

import dev.jdtech.tubedroid.desktop.Downloads
import dev.jdtech.tubedroid.desktop.jrwi.isSafeToOpen
import dev.jdtech.tubedroid.desktop.ui.openableUri

/**
 * Tries what Winchivist hands to Windows to open: only web addresses with a host and mail
 * addresses, out of anything a comment, post or description can hold; only files of kinds that open
 * to be looked at or played, not run; and file names Windows can't take as a device. The build on
 * GitHub runs it with the page renders.
 */
internal fun checkOpening() {
    val opened =
        listOf(
            "https://example.com/a?b=c",
            "HTTP://example.com",
            "mailto:someone@example.com",
            " https://example.com/padded ",
        )
    val refused =
        listOf(
            "file:///C:/Windows/System32/calc.exe",
            "\\\\server\\share\\setup.exe",
            "ms-settings:privacy",
            "tel:+31201234567",
            "javascript:alert(1)",
            "https:///no-host",
            "http:\\\\server\\share",
            "search-ms:query=x",
            "",
            "not an address",
        )
    opened.forEach { expect(openableUri(it) != null) { "$it should open" } }
    refused.forEach { expect(openableUri(it) == null) { "$it shouldn't be handed to Windows" } }

    listOf("notes.pdf", "map.PNG", "song.flac", "pack.zip").forEach {
        expect(isSafeToOpen(it)) { "$it should open" }
    }
    listOf("setup.exe", "run.bat", "x.cmd", "a.lnk", "s.js", "p.ps1", "h.hta", "noend", "i.msi")
        .forEach { expect(!isSafeToOpen(it)) { "$it shouldn't be opened, only shown" } }

    expect(Downloads.safeName("CON") == "_CON") { "CON is a device name" }
    expect(Downloads.safeName("nul.txt") == "_nul.txt") { "NUL is a device name with an end too" }
    expect(Downloads.safeName("Console") == "Console") { "Console is an ordinary name" }
    expect('\\' !in Downloads.safeName("..\\..\\x") && '/' !in Downloads.safeName("../x")) {
        "a name can't leave its folder"
    }
    println(
        "Opening check passed: ${opened.size} addresses opened, ${refused.size} refused, " +
            "files that run shown in their folder, device names made safe"
    )
}

private inline fun expect(holds: Boolean, what: () -> String) {
    if (!holds) throw IllegalStateException("Opening check: ${what()}")
}
