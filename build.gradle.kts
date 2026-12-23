// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// ── Version bump task ────────────────────────────────────────────────────────
// Versions are YEAR.MONTH.NUMBER: the number starts at 1 every month. Run it from Android
// Studio's Gradle panel (Tasks > versioning) or with ./gradlew bumpVersion. It rewrites
// appVersion in gradle.properties.
val versionFile: File = layout.projectDirectory.file("gradle.properties").asFile
val versionLine = Regex("""(?m)^appVersion=(\d+)\.(\d+)\.(\d+)[ \t]*$""")

tasks.register("bumpVersion") {
    group = "versioning"
    description = "Sets appVersion in gradle.properties to the next version of this month"
    doLast {
        val text = versionFile.readText()
        val match = versionLine.find(text)
            ?: throw GradleException("appVersion=YEAR.MONTH.NUMBER not found in gradle.properties")
        val (year, month, number) = match.destructured.toList().map { it.toInt() }
        val today = java.time.LocalDate.now()
        val sameMonth = year == today.year && month == today.monthValue
        val next = "${today.year}.${today.monthValue}.${if (sameMonth) number + 1 else 1}"
        versionFile.writeText(text.replaceRange(match.range, "appVersion=$next"))
        println("appVersion: $year.$month.$number -> $next")
    }
}
