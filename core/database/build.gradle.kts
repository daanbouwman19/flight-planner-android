plugins {
    alias(libs.plugins.flightplanner.android.library)
    alias(libs.plugins.flightplanner.android.hilt)
    alias(libs.plugins.flightplanner.android.room)
}

android {
    namespace = "com.github.daanbouwman.flightplanner.core.database"
}

dependencies {
    api(projects.core.model)
    // The loader builds the in-memory index directly from a cursor, so it needs
    // the index type; keeping that here avoids materialising entity objects
    // purely to hand them to another layer.
    api(projects.core.routing)
    implementation(libs.kotlinx.coroutines.android)

    // The JUnit 5 variant by name: an Android module resolves plain `kotlin-test`
    // through a variant that maps to JUnit 4, where `kotlin.test.Test` is simply
    // absent. See `:app`'s build.gradle.kts for the same note.
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    // `FlightLogDaoTest` runs the real Room SQL against an in-memory database
    // under Robolectric. `RobolectricTestRunner` is a JUnit 4 `Runner`, so the
    // vintage engine is what lets this module's JUnit 5 platform discover it —
    // the same pairing `:app` gets from its convention plugin.
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit5.vintage.engine)

    // `UserDatabaseMigrationTest` drives the generated auto-migrations against a
    // real version-1 file on a device: `MigrationTestHelper` reads the exported
    // schema JSONs (which the Room Gradle plugin publishes as androidTest assets)
    // and opens the result through the same `AndroidSQLiteDriver` the app uses.
    // The runner is named explicitly because ext-junit does not bring it and
    // nothing else here does.
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.room.testing)
}
