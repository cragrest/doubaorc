# 保留本应用全部类。
# 手拼 JSON 的字段名、无障碍服务的类名（系统按清单里的字符串实例化）都怕混淆，
# 这类错只在运行时炸，不值得为几 KB 去赌。
# 注意：release 目前 isMinifyEnabled = false，本文件暂不生效，改包名时别忘了同步这里。
-keep class com.windrest.doubaorc.** { *; }
