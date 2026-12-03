plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    kotlin("kapt")
}

android {
    namespace = "com.survey.s2p"
    compileSdk = 35
    val debugApiBaseUrl = (project.findProperty("SURVEY_API_BASE_URL_DEBUG") as String?) ?: "http://192.168.1.55:8000/"
    val releaseApiBaseUrl = (project.findProperty("SURVEY_API_BASE_URL_RELEASE") as String?) ?: "https://survey360-backend-zg7yhwv6aa-el.a.run.app/"

    defaultConfig {
        applicationId = "com.survey.s2p"
        minSdk = 29
        targetSdk = 35
        versionCode = 58
        versionName = libs.versions.insta.get()
        // multiDexEnabled not needed — minSdk 29 handles multi-DEX natively
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            //noinspection ChromeOsAbiSupport
            abiFilters += listOf("arm64-v8a")
        }
        buildConfigField("String", "SURVEY_API_BASE_URL", "\"$debugApiBaseUrl\"")
    }

    packaging {
        jniLibs {
            pickFirsts += listOf("**/*.so")
        }
        resources {
            excludes += listOf(
                "META-INF/rxjava.properties"
            )

            pickFirsts += listOf(
                "lib/arm64-v8a/libc++_shared.so"
            )
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file("sdk.jks")
            storePassword = "insta360"
            keyAlias = "insta360"
            keyPassword = "insta360"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
            buildConfigField("String", "SURVEY_API_BASE_URL", "\"$releaseApiBaseUrl\"")
            buildConfigField("boolean", "ENABLE_FILTER_DEBUG_PANEL", "false")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
            )
        }
        debug {
            buildConfigField("String", "SURVEY_API_BASE_URL", "\"$debugApiBaseUrl\"")
            buildConfigField("boolean", "ENABLE_FILTER_DEBUG_PANEL", "true")
        }
    }

    applicationVariants.configureEach {
        outputs.all {
            if (this is com.android.build.gradle.internal.api.BaseVariantOutputImpl) {
                outputFileName = "insta_sdk_demo_${buildType.name}_${versionName}.apk"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.recyclerview)
    implementation(libs.preference)
    implementation(libs.preference.ktx)
    implementation(libs.material)
    implementation(libs.androidx.viewbinding)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.swiperefreshlayout)

    implementation(libs.xx.permissions)
    implementation(libs.flowlayout)
    implementation(libs.lottie)
    implementation(libs.glide)
    kapt(libs.glide.compiler)
    implementation(libs.immersionbar)
    implementation(libs.xlog)
    implementation(libs.filepicker)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    kapt(libs.room.compiler)
    implementation(libs.retrofit)
    implementation(libs.converter.gson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation("com.google.android.gms:play-services-location:21.3.0")

    implementation(libs.insta.camera) {
        exclude(group = "com.arashivision.sdk", module = "snpe")
        exclude(group = "com.arashivision.sdk", module = "bmgmedia")
    }
    implementation(libs.insta.media) {
        exclude(group = "com.arashivision.sdk", module = "snpe")
        exclude(group = "com.arashivision.sdk", module = "bmgmedia")
    }

    implementation(files("libs/glide_transformations.jar"))
    implementation(files("libs/bmgmedia.jar"))
}