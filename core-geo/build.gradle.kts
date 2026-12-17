plugins {
    alias(libs.plugins.jetbrains.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // SpoofMotionConfig.fromJson 需要 org.json；JVM 单元测试由 testImplementation 提供，
    // Android 侧（xposed / service / app）使用系统自带的 org.json 实现。
    compileOnly(libs.org.json)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
