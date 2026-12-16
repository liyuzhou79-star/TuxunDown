package com.tuxundown.android.core

/**
 * QUIC experiment Step 5: the settings search index for the
 * two/three-level settings menu. Every control on the old
 * single settings page has exactly one entry here — 45 main
 * items plus the 10 sub-items that appear when their parent
 * switch is on （限速计划时段 3, 代理字段 5, 静默时段 2) — so a
 * keyword can jump straight to the page and card that holds
 * the item instead of filtering whole groups like the old
 * search did. Pure data + matching; the UI lives in
 * MainActivity's SettingsScreen.
 *
 * [page] is the settings page key ("download", "network",
 * "notify", "look", "cardfields", "storage", "advanced",
 * "about"); [anchor] is the LazyColumn item key of the card
 * holding the control on that page (several entries may share
 * one anchor when the old page kept them in one segment).
 * [keywords] carries the common names and synonyms users
 * actually type; the title and page title are matched too.
 */
object SettingsSearch {

    data class Entry(
        val id: String,
        val title: String,
        val page: String,
        val pageTitle: String,
        val anchor: String,
        val keywords: String,
    )

    val ENTRIES: List<Entry> = listOf(
        // ---- 下载 ----
        Entry("wifiOnly", "仅 WiFi 下载", "download", "下载", "d-wifi",
            "wifi 流量 移动网络 只用wifi"),
        Entry("chargeOnly", "充电时才下载", "download", "下载", "d-charge",
            "充电 电源 插电"),
        Entry("maxConcurrent", "同时下载任务数", "download", "下载", "d-maxconc",
            "同时 任务数 并发 几个一起"),
        Entry("tailRace", "尾巴双下（实验）", "download", "下载", "d-tail",
            "尾巴 收尾 双下 最后一段"),
        Entry("autoRetry", "下载失败自动重试", "download", "下载", "d-retry",
            "重试 失败 自动再试"),
        Entry("bootResume", "开机后自动恢复未完成任务", "download", "下载", "d-boot",
            "开机 自启 重启 恢复 续传"),
        Entry("autoVerify", "下完自动校验文件完整性", "download", "下载", "d-verify",
            "校验 哈希 完整性 sha md5"),
        Entry("autoSidecar", "自动读取校验文件", "download", "下载", "d-sidecar",
            "校验文件 边车 sha256 md5 自动读取"),
        // ---- 网络 ----
        Entry("quic", "QUIC / HTTP/3（实验）", "network", "网络", "n-quic",
            "quic http3 http/3 协议"),
        Entry("proxy", "下载代理", "network", "网络", "n-proxy",
            "代理 proxy http socks"),
        Entry("proxyType", "代理类型", "network", "网络", "n-proxy",
            "代理 类型 http socks5"),
        Entry("proxyHost", "代理主机地址", "network", "网络", "n-proxy",
            "代理 主机 地址 服务器"),
        Entry("proxyPort", "代理端口", "network", "网络", "n-proxy",
            "代理 端口"),
        Entry("proxyUser", "代理用户名", "network", "网络", "n-proxy",
            "代理 用户名 认证 账号"),
        Entry("proxyPass", "代理密码", "network", "网络", "n-proxy",
            "代理 密码 认证"),
        Entry("dualChannel", "WiFi＋流量双通道", "network", "网络", "n-dual",
            "双通道 wifi 流量 一起下"),
        Entry("connCap", "全局连接上限", "network", "网络", "n-conncap",
            "连接上限 总连接 连接数 上限 线程"),
        Entry("speedLimit", "全局限速", "network", "网络", "n-limit",
            "限速 速度 上限 带宽"),
        Entry("schedOn", "限速计划", "network", "网络", "n-limit",
            "限速计划 计划 时段 夜间 分时"),
        Entry("schedLimit", "计划时段内的全局限速", "network", "网络", "n-limit",
            "限速计划 时段限速 夜间限速"),
        Entry("schedStart", "限速计划开始时间", "network", "网络", "n-limit",
            "限速计划 开始时间 时段"),
        Entry("schedEnd", "限速计划结束时间", "network", "网络", "n-limit",
            "限速计划 结束时间 时段"),
        Entry("trafficGuard", "流量保护", "network", "网络", "n-traffic",
            "流量保护 流量 阈值 提醒"),
        Entry("userAgent", "User-Agent", "network", "网络", "n-ua",
            "user-agent ua 浏览器标识"),
        // ---- 通知与提示 ----
        Entry("vibrate", "下载完成震动", "notify", "通知与提示", "t-vibrate",
            "震动 振动 提示"),
        Entry("sound", "下载完成提示音", "notify", "通知与提示", "t-sound",
            "声音 响铃 提示音"),
        Entry("quiet", "通知静默时段", "notify", "通知与提示", "t-quiet",
            "静默 夜间 勿扰 时段"),
        Entry("quietStart", "静默时段开始时间", "notify", "通知与提示", "t-quiet",
            "静默 开始时间 勿扰"),
        Entry("quietEnd", "静默时段结束时间", "notify", "通知与提示", "t-quiet",
            "静默 结束时间 勿扰"),
        Entry("autoInstall", "下载完成后自动安装", "notify", "通知与提示", "t-install",
            "自动安装 安装 apk"),
        Entry("autoOpen", "下载完成后自动打开", "notify", "通知与提示", "t-open",
            "自动打开 打开文件"),
        // ---- 外观 ----
        Entry("amoled", "AMOLED 纯黑", "look", "外观", "l-amoled",
            "amoled 纯黑 深色 暗色 主题 黑色"),
        Entry("cardFields", "任务卡片显示", "look", "外观", "l-cardentry",
            "任务卡片 卡片 字段 显示 详情"),
        // ---- 外观 → 任务卡片显示（三级）----
        Entry("cardAvgSpeed", "卡片：平均速度", "cardfields", "外观 · 任务卡片显示", "c-fields",
            "平均速度 卡片"),
        Entry("cardRetry", "卡片：重试次数", "cardfields", "外观 · 任务卡片显示", "c-fields",
            "重试次数 卡片"),
        Entry("cardCreated", "卡片：创建时间", "cardfields", "外观 · 任务卡片显示", "c-fields",
            "创建时间 卡片"),
        Entry("cardHost", "卡片：来源站点", "cardfields", "外观 · 任务卡片显示", "c-fields",
            "来源站点 域名 卡片"),
        Entry("cardChunks", "卡片：分片进度", "cardfields", "外观 · 任务卡片显示", "c-fields",
            "分片 分片图 卡片"),
        Entry("cardProfile", "卡片：服务器画像", "cardfields", "外观 · 任务卡片显示", "c-fields",
            "服务器画像 卡片"),
        // ---- 存储与文件 ----
        Entry("downloadDir", "下载目录", "storage", "存储与文件", "s-dir",
            "下载目录 文件夹 保存位置 路径"),
        Entry("sortFolders", "按类型分文件夹", "storage", "存储与文件", "s-sort",
            "分类 分文件夹 类型 子文件夹"),
        Entry("autoExtract", "下完自动解压 zip 压缩包", "storage", "存储与文件", "s-extract",
            "解压 zip 压缩包 自动解压"),
        Entry("orphanPart", "清理孤儿 .part 文件", "storage", "存储与文件", "s-orphan",
            "孤儿 清理 part 半成品"),
        Entry("archiveDays", "已完成任务自动归档", "storage", "存储与文件", "s-archive",
            "归档 旧记录 自动收起"),
        Entry("cleanupRecords", "清理旧任务记录", "storage", "存储与文件", "s-cleanup",
            "清理 旧记录 删除记录"),
        // ---- 高级·诊断 ----
        Entry("battery", "后台保活（电池白名单）", "advanced", "高级·诊断", "a-battery",
            "后台 保活 电池 白名单 省电 冻结"),
        Entry("keepCpu", "下载中保持运行（息屏不降速）", "advanced", "高级·诊断", "a-keepcpu",
            "息屏 保持运行 cpu 降速 后台"),
        Entry("diagnostics", "诊断（本地自检）", "advanced", "高级·诊断", "a-diag",
            "诊断 自检 体检 报障 日志"),
        Entry("exportBackup", "导出全部备份", "advanced", "高级·诊断", "a-backup",
            "备份 导出 数据"),
        Entry("importBackup", "导入备份", "advanced", "高级·诊断", "a-backup",
            "备份 导入 恢复"),
        Entry("migration", "导出完整迁移包", "advanced", "高级·诊断", "a-migration",
            "迁移 迁移包 换手机 学习数据 统计"),
        Entry("help", "帮助中心", "advanced", "高级·诊断", "a-help",
            "帮助 常见问题"),
        Entry("guide", "新手引导", "advanced", "高级·诊断", "a-guide",
            "引导 新手引导"),
        // ---- 关于 ----
        Entry("checkUpdate", "检查更新", "about", "关于", "about-update",
            "检查更新 更新 新版本"),
        Entry("releasesPage", "打开 GitHub 发布页", "about", "关于", "about-update",
            "github 发布页 更新 下载"),
        Entry("changelog", "更新日志", "about", "关于", "about-changelog",
            "更新日志 历史 版本"),
        Entry("sourceCode", "查看原始码", "about", "关于", "about-links",
            "原始码 源码 github 开源"),
        Entry("license", "开放原始码许可", "about", "关于", "about-links",
            "许可 gpl 开源协议 license"),
        Entry("exportLog", "导出日志", "about", "关于", "about-debug",
            "日志 导出日志 侦错 调试"),
    )

    /**
     * Keyword match: every whitespace-separated token of the
     * query must appear in the entry's title, page title, or
     * keywords (case-insensitive). A blank query matches
     * nothing — the level-1 page shows the category list then.
     */
    fun search(query: String): List<Entry> {
        val tokens = query.trim().lowercase()
            .split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return ENTRIES.filter { e ->
            val hay = (e.title + " " + e.pageTitle + " " + e.keywords).lowercase()
            tokens.all { it in hay }
        }
    }
}
