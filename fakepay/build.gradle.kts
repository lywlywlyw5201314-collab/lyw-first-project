// FakePay — 模拟第三方支付通知(微信/支付宝/滴滴), 用于测试 审记账 的通知监听链路
// AGP 9.x 内置 Kotlin 支持(与主 app 一致, 不单独应用 KGP 插件); Gradle 9 + JDK 17
plugins {
    id("com.android.application") version "9.5.0" apply false
}
