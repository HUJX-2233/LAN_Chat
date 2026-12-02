// ChatStore 合同用例的共享模块。
//
// 为什么单独一个模块：`:protocol` 自己的 test 源集不能依赖本工程的 testFixtures（Gradle 拒绝自依赖），
// 而 Room 实现的断言必须在 androidTest（有 Android runtime）里跑。两边共用同一份断言只能放在第三个模块。
// 本模块只做「测试代码的库」，不进任何 APK。
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // api：使用方（:protocol:test、:app:androidTest）需要同时看到 ChatStore 与 JUnit 的注解。
    api(project(":protocol"))
    api("junit:junit:4.13.2")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
