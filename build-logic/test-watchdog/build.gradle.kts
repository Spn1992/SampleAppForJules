plugins {
    `java-library`
}

group = "com.mysmsapp.privatesms.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    compileOnly(libs.junit.platform.launcher)
}
