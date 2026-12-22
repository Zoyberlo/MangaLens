// Turns on LiveTranslationRun for one Gradle run, and nothing else sets its
// switch, so the gate and CI never reach the network. -PtranslationLive=<provider>
// picks the provider (google, the only one so far). How to run it:
// .agent/processes/verify.md, "The translation score".
// With -PtranslationRefresh it turns on BubblePagesTest's fixture refresh
// instead, which rewrites the fixtures' bubble data from the local page images.
// With -PtranslationReread it turns on RereadPagesTest instead, which reads the
// lines of the local page images again with the app's recognizers and rewrites
// the fixtures' readings; the desktop ONNX Runtime comes along for that run only.
// With -PtranslationMissing a live run asks only for the texts nothing is stored
// for: the provider's answers vary from day to day, and re-asking them all
// would mix that into the score of a small change.

// beforeProject, not allprojects: the build runs with isolated projects. The
// action refers to nothing of this script, or the configuration cache cannot
// store it.
gradle.lifecycle.beforeProject {
    val refresh = providers.gradleProperty("translationRefresh").isPresent
    val reread = providers.gradleProperty("translationReread").isPresent
    if (reread) {
        pluginManager.withPlugin("com.android.application") {
            // The version of onnxruntime-android in gradle/libs.versions.toml: same
            // classes, with the desktop's native library
            dependencies.add("testRuntimeOnly", "com.microsoft.onnxruntime:onnxruntime:1.20.0")
        }
    }
    val live = providers.gradleProperty("translationLive").getOrElse("google")
    val missing = providers.gradleProperty("translationMissing").isPresent
    tasks.withType(Test::class.java).configureEach {
        if (refresh) {
            systemProperty("translation.refresh", "true")
        } else if (reread) {
            systemProperty("translation.reread", "true")
        } else {
            systemProperty("translation.live", live)
            if (missing) systemProperty("translation.missing", "true")
        }
        // A live run asks the provider again even when nothing else changed
        outputs.upToDateWhen { false }
    }
}
