package com.example.ui.screens

import com.example.domain.HabitRule

internal val HabitRule.displayTitle: String
    get() = when (title) {
        "子时前收心早睡" -> "按时入睡"
        "每日深度闭关一题" -> "每天独立思考一道题"
        else -> title
    }

// 旧版生成的状态提示、预设习惯和账本内容只在显示时转换，保留原始记录。
internal fun String.displayText(): String = replace("已进入闭关态（LOCKED）：请先在草稿板独立推演", "先写下自己的思路。")
    .replace("已摄入私有线索库（闭关期锁定），点击即可发起闭关挑战！", "素材已保存，可以开始思考了。")
    .replace("结晶蓄火成功！规则分 +5，已生成个人认知结晶卡与明日引子。", "已保存笔记和明日延伸问题，自律分 +5。")
    .replace("子时前收心早睡", "按时入睡").replace("每日深度闭关一题", "每天独立思考一道题")
    .replace("阴暗潮湿态已彻底接管书案", "自律分已低于安全线")
    .replace("顺利守约早睡", "早睡已达标").replace("判定违约", "未达标")
    .replace("主动亮屏沉迷", "使用手机").replace("无作弊早睡回溯", "早睡核验")
    .replace("已更新为 DORMANT", "已改为休眠").replace("已更新为 ACTIVE", "已启用")
    .replace("已更新为 BENCH_POOL", "已移入备选列表")
    .replace("闭关结晶", "思考练习").replace("闭关", "思考").replace("破悱而发 · 助发区", "复述整理")
    .replace("认知结晶卡", "思维笔记").replace("结晶卡", "笔记").replace("结晶", "笔记")
    .replace("规则分", "自律分").replace("未熟之果", "待重练").replace("变式重炼", "换题重练")
    .replace("防暴走初筛生效", "最多同时 3 个习惯").replace("候补池", "备选列表")
    .replace("契约守约打卡", "完成打卡").replace("契约违约自报", "今天没做到")
    .replace("契约", "习惯").replace("守约成功", "打卡成功").replace("守约打卡", "打卡")
    .replace("退堂", "放弃本题").replace("严师模式", "严格点评").replace("同窗模式", "温和引导")
    .replace("书院", "").replace("棘轮爬坡", "提高目标").replace("体能还债", "运动补打卡")
    .replace("体能债", "运动补打卡").replace("体能赎罪窗口", "运动补打卡时间").replace("赎罪债", "补打卡")
    .replace("戴罪立功", "").replace("还债", "补打卡").replace("阴暗潮湿态已驱散", "状态已恢复正常")
    .replace("平滑降级为保底轨", "切换快速模式").replace("保底轨", "快速模式").replace("摄入", "导入素材")
