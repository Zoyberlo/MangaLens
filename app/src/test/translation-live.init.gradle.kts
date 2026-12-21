// Turns on LiveTranslationRun for one Gradle run, and nothing else sets its
// switch, so the gate and CI never reach the network. -PtranslationLive=<provider>
// picks the provider (google, the only one so far). How to run it:
// .agent/processes/verify.md, "The translation score".

// beforeProject, not allprojects: the build runs with isolated projects. The
// action refers to nothing of this script, or the configuration cache cannot
// store it.
gradle.lifecycle.beforeProject {
    val live = providers.gradleProperty("translationLive").getOrElse("google")
    tasks.withType(Test::class.java).configureEach {
        systemProperty("translation.live", live)
        // A live run asks the provider again even when nothing else changed
        outputs.upToDateWhen { false }
    }
}
