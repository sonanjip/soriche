// Demo-only app that posts sample notifications as two fictional apps, so the README demo has "other apps" to manage.
// Not part of Soriche's release: build with ./gradlew :demo:assembleShopDebug :demo:assembleChatDebug.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.taehunkim.soriche.demo"
    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.taehunkim.soriche.demo"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    flavorDimensions += "sender"
    productFlavors {
        create("shop") { dimension = "sender"; applicationIdSuffix = ".shop" }
        create("chat") { dimension = "sender"; applicationIdSuffix = ".chat" }
    }
}
