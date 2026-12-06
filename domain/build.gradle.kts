plugins {
    alias(libs.plugins.privatesms.jvm.library)
}

dependencies {
    api(project(":core:model"))
}
