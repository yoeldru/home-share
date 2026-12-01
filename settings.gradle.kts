// נכתב: 2026-12-01 22:25 (שעון ישראל)
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "home-share"
include(":app")
