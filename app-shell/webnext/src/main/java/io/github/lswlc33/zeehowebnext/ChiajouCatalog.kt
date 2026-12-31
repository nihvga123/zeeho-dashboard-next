package io.github.lswlc33.zeehowebnext

/**
 * 甲胄控制器的原版 135 项配置表。
 *
 * 显示层完全按原版小程序：20 个分组、组内顺序、中文名、选项、默认值都保持旧表。
 * 技术参数来自 DNx 控制器 166 回传的 DCF 定义（DalaLib_DNx_0001_26112301_10000.dcf）：
 * id、bool_bit、data_type、字节宽度、write_K/write_B、min/max、读写属性由 DCF 提供。
 *
 * 换算：写值用 DCF 的 write_K/write_B；读值取它的逆 raw/write_K。
 * 位型开关和数值型 0/1 开关分开判断：是否按位操作一律看 ChiajouSpec.isBit，不看界面 kind。
 * 恢复出厂设置和重启控制器仍放在原来的页尾分组，并强制不可写。
 */
internal enum class ChiajouKind { SWITCH, NUMBER, SELECT }

internal data class ChiajouOption(val value: Int, val label: String)

internal data class ChiajouItem(
    val id: Int,
    /** 位型参数的位号；数值型为 0。 */
    val boolBit: Int,
    val name: String,
    val group: String,
    val kind: ChiajouKind,
    val unit: String,
    val options: List<ChiajouOption>,
    val defaultValue: Double,
) {
    /** 界面键：位型参数同 id 共用一份寄存器，必须带上位号（个别数值项也带位号）。 */
    val key: Int get() = ((id and 0xFFFF) shl 5) or (boolBit and 0x1F)

    val isSwitch: Boolean get() = kind == ChiajouKind.SWITCH

    /** 下拉型取选项标签，认不出就退回数值。 */
    fun optionLabel(value: Double): String =
        options.firstOrNull { it.value == value.toInt() }?.label ?: value.toInt().toString()
}

internal data class ChiajouGroup(val name: String, val items: List<ChiajouItem>)

internal data class ChiajouDefinition(val item: ChiajouItem, val spec: ChiajouSpec)

private fun dcfPart1(): List<ChiajouDefinition> = listOf(
    dcf(0x0095, 0, "最大速度", "电机参数", ChiajouKind.NUMBER, "rpm", emptyList(), 1500.0, dt=0, rang=2, wk=1.0, wb=0.0, min=500.0, max=10000.0, pt=0, em=1.0, rd=true, wr=true, seq=72, en="Typical Max Speed", lang=71),
    dcf(0x0098, 0, "电机极对数", "电机参数", ChiajouKind.NUMBER, "", emptyList(), 24.0, dt=0, rang=1, wk=1.0, wb=0.0, min=2.0, max=64.0, pt=0, em=1.0, rd=true, wr=true, seq=78, en="Motor Poles", lang=77),
    dcf(0x0030, 3, "切换电机旋转方向", "电机参数", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=75, en="Swap Motor Direction", lang=74),
    dcf(0x00D1, 0, "HALL传感器类型", "电机参数", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "120°安装方式1"), ChiajouOption(1, "120°安装方式2"), ChiajouOption(2, "60°安装方式1"), ChiajouOption(3, "60°安装方式2"), ChiajouOption(4, "60°安装方式3")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=6.0, pt=0, em=1.0, rd=true, wr=true, seq=98, en="Hall Type", lang=97),
    dcf(0x00D5, 0, "位置传感器偏置角度", "电机参数", ChiajouKind.NUMBER, "°", emptyList(), 0.0, dt=0, rang=2, wk=1000.0, wb=0.0, min=0.0, max=1.0, pt=3, em=0.001, rd=true, wr=true, seq=101, en="Encoder Offset", lang=100),
    dcf(0x0030, 6, "电机温度保护使能", "电机参数", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=103, en="Sensor Enable", lang=102),
    dcf(0x00E6, 0, "电机温度传感器类型", "电机参数", ChiajouKind.SELECT, "", listOf(ChiajouOption(1, "KTY84"), ChiajouOption(2, "PT1000"), ChiajouOption(3, "NTC5K"), ChiajouOption(4, "NTC10K"), ChiajouOption(5, "KTY83")), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=1.0, max=5.0, pt=0, em=1.0, rd=true, wr=true, seq=104, en="Sensor Type", lang=103),
    dcf(0x0038, 0, "控制模式选择", "控制模式", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "速度控制模式"), ChiajouOption(1, "扭矩控制模式"), ChiajouOption(2, "速度限制模式")), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=3.0, pt=0, em=1.0, rd=true, wr=true, seq=2, en="Control Mode Select", lang=1),
    dcf(0x00F9, 0, "电池电压等级", "电压参数", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "48V"), ChiajouOption(1, "60V"), ChiajouOption(2, "72V"), ChiajouOption(3, "84V"), ChiajouOption(4, "96V")), 2.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=4.0, pt=0, em=1.0, rd=true, wr=true, seq=109, en="Nominal Voltage", lang=108),
    dcf(0x00FC, 0, "过压降速阈值", "电压参数", ChiajouKind.NUMBER, "V", emptyList(), 88.0, dt=0, rang=1, wk=1.0, wb=0.0, min=48.0, max=144.0, pt=1, em=0.1, rd=true, wr=true, seq=110, en="User Overvoltage", lang=109),
    dcf(0x00FE, 0, "过压关断阈值", "电压参数", ChiajouKind.NUMBER, "V", emptyList(), 90.0, dt=0, rang=1, wk=1.0, wb=0.0, min=48.0, max=144.0, pt=1, em=0.1, rd=true, wr=true, seq=111, en="User Severe Overvoltage", lang=110),
    dcf(0x00FD, 0, "欠压降速阈值", "电压参数", ChiajouKind.NUMBER, "V", emptyList(), 65.0, dt=0, rang=1, wk=1.0, wb=0.0, min=36.0, max=84.0, pt=1, em=0.1, rd=true, wr=true, seq=112, en="User Undervoltage", lang=111),
    dcf(0x00FF, 0, "欠压关断阈值", "电压参数", ChiajouKind.NUMBER, "V", emptyList(), 60.0, dt=0, rang=1, wk=1.0, wb=0.0, min=36.0, max=84.0, pt=1, em=0.1, rd=true, wr=true, seq=113, en="User Severe Undervoltage", lang=112),
    dcf(0x0068, 0, "相线电流", "电流参数", ChiajouKind.NUMBER, "A", emptyList(), 300.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=2000.0, pt=0, em=1.0, rd=true, wr=true, seq=14, en="Phase Current", lang=13),
    dcf(0x0069, 0, "母线电流", "电流参数", ChiajouKind.NUMBER, "A", emptyList(), 90.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=800.0, pt=0, em=1.0, rd=true, wr=true, seq=15, en="Bus Current", lang=14),
    dcf(0x00A3, 0, "最大弱磁电流", "电流参数", ChiajouKind.NUMBER, "A", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=800.0, pt=0, em=1.0, rd=true, wr=true, seq=88, en="Max FieldWeak Current", lang=87),
    dcf(0x0086, 0, "油门类型", "转把参数", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "线性"), ChiajouOption(1, "柔和"), ChiajouOption(2, "暴力"), ChiajouOption(3, "自定义")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=3.0, pt=0, em=1.0, rd=true, wr=true, seq=25, en="Throttle Type", lang=24),
    dcf(0x009C, 0, "油门曲线Y1", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 30.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=26, en="Map1 (10%)", lang=25),
    dcf(0x009D, 0, "油门曲线Y2", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 50.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=27, en="Map2 (20%)", lang=26),
    dcf(0x009E, 0, "油门曲线Y3", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 70.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=28, en="Map3 (30%)", lang=27),
    dcf(0x009F, 0, "油门曲线X1/Y4", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 30.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=29, en="Map4 (40%)", lang=28),
    dcf(0x00A8, 0, "油门曲线X2/Y5", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 50.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=30, en="Map5 (50%)", lang=29),
    dcf(0x00A9, 0, "油门曲线X3/Y6", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 70.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=31, en="Map6 (60%)", lang=30),
    dcf(0x0219, 0, "油门曲线Y7", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 70.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=32, en="Map7 (70%)", lang=31),
    dcf(0x021A, 0, "油门曲线Y8", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 80.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=33, en="Map8 (80%)", lang=32),
    dcf(0x021B, 0, "油门曲线Y9", "转把参数", ChiajouKind.NUMBER, "%", emptyList(), 90.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=34, en="Map9 (90%)", lang=33),
    dcf(0x0080, 0, "油门起始电压", "转把参数", ChiajouKind.NUMBER, "V", emptyList(), 1.2, dt=0, rang=2, wk=100.0, wb=0.0, min=0.01, max=5.0, pt=2, em=0.01, rd=true, wr=true, seq=19, en="Deadband", lang=18),
    dcf(0x0081, 0, "满油门电压", "转把参数", ChiajouKind.NUMBER, "V", emptyList(), 4.0, dt=0, rang=2, wk=100.0, wb=0.0, min=0.01, max=5.0, pt=2, em=0.01, rd=true, wr=true, seq=20, en="Max", lang=19),
    dcf(0x0084, 0, "油门低电压故障阈值", "转把参数", ChiajouKind.NUMBER, "V", emptyList(), 0.5, dt=0, rang=2, wk=100.0, wb=0.0, min=0.0, max=24.0, pt=2, em=0.01, rd=true, wr=true, seq=23, en="Fault Min Voltage", lang=22),
    dcf(0x0085, 0, "油门高电压故障阈值", "转把参数", ChiajouKind.NUMBER, "V", emptyList(), 4.5, dt=0, rang=2, wk=100.0, wb=0.0, min=0.01, max=24.0, pt=2, em=0.01, rd=true, wr=true, seq=24, en="Fault Max Voltage", lang=23),
    dcf(0x0087, 0, "输出量设置点STP1", "油门加速度", ChiajouKind.NUMBER, "%", emptyList(), 10.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=36, en="P1 Output", lang=35),
    dcf(0x0088, 0, "输出量设置点STP2", "油门加速度", ChiajouKind.NUMBER, "%", emptyList(), 50.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=37, en="P2 Output", lang=36),
    dcf(0x0089, 0, "输出量设置点STP3", "油门加速度", ChiajouKind.NUMBER, "%", emptyList(), 80.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=38, en="P3 Output", lang=37),
    dcf(0x008A, 0, "加速时间T1", "油门加速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=39, en="Accel Time1", lang=38),
    dcf(0x008B, 0, "加速时间T2", "油门加速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=40, en="Accel Time2", lang=39),
    dcf(0x008C, 0, "加速时间T3", "油门加速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=41, en="Accel Time3", lang=40),
    dcf(0x008D, 0, "加速时间T4", "油门加速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=42, en="Accel Time4", lang=41),
    dcf(0x008E, 0, "输出量设置点STP1", "油门减速度", ChiajouKind.NUMBER, "%", emptyList(), 10.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=44, en="P1 Output", lang=43),
    dcf(0x008F, 0, "输出量设置点STP2", "油门减速度", ChiajouKind.NUMBER, "%", emptyList(), 50.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=45, en="P2 Output", lang=44),
    dcf(0x0090, 0, "输出量设置点STP3", "油门减速度", ChiajouKind.NUMBER, "%", emptyList(), 80.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=46, en="P3 Output", lang=45),
)

private fun dcfPart2(): List<ChiajouDefinition> = listOf(
    dcf(0x0091, 0, "减速时间T1", "油门减速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=47, en="Decel Time1", lang=46),
    dcf(0x0092, 0, "减速时间T2", "油门减速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=48, en="Decel Time2", lang=47),
    dcf(0x0093, 0, "减速时间T3", "油门减速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=49, en="Decel Time3", lang=48),
    dcf(0x0094, 0, "减速时间T4", "油门减速度", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=1.0, max=1000.0, pt=0, em=1.0, rd=true, wr=true, seq=50, en="Decel Time4", lang=49),
    dcf(0x0033, 2, "限速使能", "限速设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=213, en="Speed Limiter Enabled", lang=212),
    dcf(0x0033, 3, "限速三速有效使能", "限速设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=215, en="Speed Limiter ThreeSpeed Mode Enabled", lang=214),
    dcf(0x013C, 0, "限速比例", "限速设置", ChiajouKind.NUMBER, "%", emptyList(), 25.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=216, en="Speed Limit Ratio", lang=215),
    dcf(0x013E, 0, "母线电流限流比例", "限速设置", ChiajouKind.NUMBER, "%", emptyList(), 50.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=218, en="Bus Current Limit Ratio", lang=217),
    dcf(0x0033, 6, "三速功能使能", "三速设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=226, en="Three Speed Enabled", lang=225),
    dcf(0x0143, 0, "挡位模式选择", "三速设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(1, "加减三挡"), ChiajouOption(3, "加减二档"), ChiajouOption(4, "加减五档"), ChiajouOption(5, "自定义挡位")), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=227, en="Three Speed Mode Selection", lang=226),
    dcf(0x0144, 0, "默认开机挡位", "三速设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=5.0, pt=0, em=1.0, rd=true, wr=true, seq=228, en="Default Gear At Startup", lang=227),
    dcf(0x0033, 7, "挡位记忆使能", "三速设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=229, en="Gear Record Enable", lang=228),
    dcf(0x0145, 0, "低速比例", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 30.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=231, en="Low Speed Ratio", lang=230),
    dcf(0x0146, 0, "低速母线电流限制", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 100.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=232, en="Low Speed BusCurrent Limit", lang=231),
    dcf(0x0147, 0, "低速弱磁电流比例", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 0.0, dt=1, rang=2, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=233, en="Low Speed FieldWeakening Current", lang=232),
    dcf(0x0148, 0, "中速比例", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 70.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=235, en="Medium Speed Ratio", lang=234),
    dcf(0x0149, 0, "中速母线电流限制", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 100.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=236, en="Medium Speed BusCurrent Limit", lang=235),
    dcf(0x014A, 0, "中速弱磁电流比例", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 50.0, dt=1, rang=2, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=237, en="Medium SpeedField Weakening Current", lang=236),
    dcf(0x014B, 0, "高速比例", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 100.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=239, en="High Speed Ratio", lang=238),
    dcf(0x014C, 0, "高速母线电流限制", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 100.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=240, en="High Speed BusCurrent Limit", lang=239),
    dcf(0x014D, 0, "高速弱磁电流比例", "三速设置", ChiajouKind.NUMBER, "%", emptyList(), 100.0, dt=1, rang=2, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=241, en="High Speed FieldWeakening Current", lang=240),
    dcf(0x0120, 0, "仪表协议", "车辆配置", ChiajouKind.NUMBER, "", emptyList(), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=155, en="Meter Type", lang=154),
    dcf(0x0100, 0, "车辆APP参数修改", "车辆配置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=157, en="Meter Parameter Modification", lang=156),
    dcf(0x0034, 0, "仪表矫正速度使能", "车辆配置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=159, en="Speed Calibration Enabled", lang=158),
    dcf(0x0121, 0, "速度矫正系数", "车辆配置", ChiajouKind.NUMBER, "%", emptyList(), 100.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=200.0, pt=0, em=1.0, rd=true, wr=true, seq=160, en="Speed Correction Factor", lang=159),
    dcf(0x0122, 0, "车辆减速箱速比", "车辆配置", ChiajouKind.NUMBER, "", emptyList(), 10.0, dt=0, rang=3, wk=100.0, wb=0.0, min=0.01, max=1000.0, pt=2, em=0.01, rd=true, wr=true, seq=151, en="Vehicle Gearbox Ratio", lang=150),
    dcf(0x0123, 0, "车辆轮胎直径", "车辆配置", ChiajouKind.NUMBER, "m", emptyList(), 0.4, dt=0, rang=2, wk=100.0, wb=0.0, min=0.01, max=5.0, pt=2, em=0.01, rd=true, wr=true, seq=152, en="Vehicle Wheel Diameter", lang=151),
    dcf(0x0034, 3, "P档", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=170, en="Park Start Mode Enable", lang=169),
    dcf(0x0032, 5, "自动回P档", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=171, en="Auto Return Park", lang=170),
    dcf(0x011F, 0, "单撑解除P档", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=168, en="Side Stand Release Park Enabled", lang=167),
    dcf(0x0034, 1, "坐垫感应", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=165, en="Sitting Bucket Enabled", lang=164),
    dcf(0x0034, 2, "单撑保护", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=167, en="Side Stand Protection Enabled", lang=166),
    dcf(0x0030, 7, "驻坡", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 1.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=178, en="Position Hold Enable", lang=177),
    dcf(0x0030, 2, "陡坡缓降", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=185, en="HDC Enabled", lang=184),
    dcf(0x0033, 1, "动能回收", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=189, en="EBS Enabled", lang=188),
    dcf(0x0032, 3, "定速巡航", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=204, en="Cruise Control Enabled", lang=203),
    dcf(0x0032, 2, "TCS", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=198, en="TCS Engagement Status", lang=197),
    dcf(0x0033, 4, "倒车", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=220, en="Reversing Enabled", lang=219),
    dcf(0x0034, 7, "刹车不断电", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=162, en="Brake Blackout Disable", lang=161),
    dcf(0x0033, 0, "急刹双闪", "车辆功能开关", ChiajouKind.SWITCH, "", emptyList(), 1.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=156, en="Emergency Brake Lights", lang=155),
)

private fun dcfPart3(): List<ChiajouDefinition> = listOf(
    dcf(0x0B3C, 0, "恢复出厂设置", "恢复出厂设置", ChiajouKind.NUMBER, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=false, seq=266, en="Z Reset Parameter", lang=265),
    dcf(0x0034, 5, "重启", "重启控制器", ChiajouKind.NUMBER, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=false, seq=270, en="Reset Controller", lang=269),
    dcf(0x011B, 0, "刹车类型", "基础功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "低刹"), ChiajouOption(1, "高刹")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=2.0, pt=0, em=1.0, rd=true, wr=true, seq=163, en="Brake Type", lang=162),
    dcf(0x0125, 0, "P档模式选择", "基础功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "P档按键启动"), ChiajouOption(1, "P档按键加刹车启动")), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=173, en="Park Function Selection", lang=172),
    dcf(0x011E, 0, "自动回P档时间", "基础功能设置", ChiajouKind.NUMBER, "s", emptyList(), 60.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=120.0, pt=1, em=0.1, rd=true, wr=true, seq=172, en="Auto Return Park Time", lang=171),
    dcf(0x011C, 0, "助力推行最大速度", "基础功能设置", ChiajouKind.NUMBER, "km/h", emptyList(), 6.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=175, en="Max Facilitative Speed", lang=174),
    dcf(0x0140, 0, "倒车输出最大输出比例", "基础功能设置", ChiajouKind.NUMBER, "%", emptyList(), 20.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=221, en="Max Reverse Output Percentage", lang=220),
    dcf(0x0141, 0, "允许输出的最小速度阈值", "基础功能设置", ChiajouKind.NUMBER, "km/h", emptyList(), 5.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=222, en="Min Reverse Engagement Speed", lang=221),
    dcf(0x0033, 5, "倒车速度模式使能", "基础功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=223, en="Reverse Speed Control Mode", lang=222),
    dcf(0x0142, 0, "速度模式使能时最大速度", "基础功能设置", ChiajouKind.NUMBER, "km/h", emptyList(), 6.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=224, en="Max Reverse Speed", lang=223),
    dcf(0x0034, 4, "应急骑行", "基础功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=176, en="EmergencyCycling Enabled", lang=175),
    dcf(0x0126, 0, "驻坡超时时间", "高级功能设置", ChiajouKind.NUMBER, "s", emptyList(), 90.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=120.0, pt=1, em=0.1, rd=true, wr=true, seq=180, en="Position Hold Timeout", lang=179),
    dcf(0x0127, 0, "驻坡强度", "高级功能设置", ChiajouKind.NUMBER, "", emptyList(), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=181, en="Position Hold Strength", lang=180),
    dcf(0x0128, 0, "驻坡最大电流", "高级功能设置", ChiajouKind.NUMBER, "A", emptyList(), 1.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=500.0, pt=0, em=1.0, rd=true, wr=true, seq=182, en="Position Hold Max Current", lang=181),
    dcf(0x010F, 0, "陡坡缓降速度阈值", "高级功能设置", ChiajouKind.NUMBER, "km/h", emptyList(), 5.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=186, en="HDC Active Speed Threshold", lang=185),
    dcf(0x0119, 0, "陡坡缓降强度", "高级功能设置", ChiajouKind.NUMBER, "", emptyList(), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=1.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=187, en="HDC Strength", lang=186),
    dcf(0x012E, 0, "动能回收激活方式选择", "高级功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "刹车激活"), ChiajouOption(1, "自动EBS")), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=190, en="EBS Activation Mode", lang=189),
    dcf(0x012F, 0, "动能回收扭矩控制类型", "高级功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "固定扭矩"), ChiajouOption(1, "线性扭矩")), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=191, en="EBS Brake Torque ControlType", lang=190),
    dcf(0x0130, 0, "动能回收强度", "高级功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "弱"), ChiajouOption(1, "适中"), ChiajouOption(2, "强")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=2.0, pt=0, em=1.0, rd=true, wr=true, seq=192, en="EBS Brake Strength", lang=191),
    dcf(0x0131, 0, "动能回收最大充电电流", "高级功能设置", ChiajouKind.NUMBER, "A", emptyList(), 20.0, dt=1, rang=2, wk=1.0, wb=0.0, min=0.0, max=80.0, pt=0, em=1.0, rd=true, wr=true, seq=193, en="EBS Max Regen Current", lang=192),
    dcf(0x0132, 0, "动能回收最大反充电压", "高级功能设置", ChiajouKind.NUMBER, "V", emptyList(), 87.0, dt=1, rang=2, wk=1.0, wb=0.0, min=0.0, max=144.0, pt=0, em=1.0, rd=true, wr=true, seq=194, en="EBS Max Regen Voltage", lang=193),
    dcf(0x0133, 0, "动能回收最低速度阈值", "高级功能设置", ChiajouKind.NUMBER, "rpm", emptyList(), 30.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=500.0, pt=0, em=1.0, rd=true, wr=true, seq=195, en="EBS Engagement Speed Threshold", lang=194),
    dcf(0x0134, 0, "动能回收最高速度阈值", "高级功能设置", ChiajouKind.NUMBER, "rpm", emptyList(), 800.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=10000.0, pt=0, em=1.0, rd=true, wr=true, seq=196, en="EBS Disengagement Speed Threshold", lang=195),
    dcf(0x0136, 0, "TCS进入灵敏度", "高级功能设置", ChiajouKind.NUMBER, "", emptyList(), 15.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=200, en="TCS Entry Threshold", lang=199),
    dcf(0x0137, 0, "TCS介入时间", "高级功能设置", ChiajouKind.NUMBER, "ms", emptyList(), 200.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=15000.0, pt=0, em=1.0, rd=true, wr=true, seq=201, en="TCS Intervention Time", lang=200),
    dcf(0x0032, 4, "动态巡航使能", "高级功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=205, en="Cruise In Motion Enabled", lang=204),
    dcf(0x0032, 7, "自动巡航使能", "高级功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=209, en="Auto Cruise Enabled", lang=208),
    dcf(0x0138, 0, "巡航激活的响应时间", "高级功能设置", ChiajouKind.NUMBER, "ms", emptyList(), 100.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=2000.0, pt=0, em=1.0, rd=true, wr=true, seq=206, en="Cruise Response Time", lang=205),
    dcf(0x014E, 0, "巡航响应强度", "高级功能设置", ChiajouKind.NUMBER, "", emptyList(), 10.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=207, en="Cruise Response Strength", lang=206),
    dcf(0x0032, 6, "巡航三速限制使能", "高级功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=2, rang=1, wk=1.0, wb=0.0, min=0.0, max=0.0, pt=0, em=0.01, rd=true, wr=true, seq=208, en="Cruise ThreeSpeed Mode Switch Enabled", lang=207),
    dcf(0x0139, 0, "巡航进入最小速度", "高级功能设置", ChiajouKind.NUMBER, "km/h", emptyList(), 10.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=20.0, pt=0, em=1.0, rd=true, wr=true, seq=210, en="Min Speed RatioForCruise Engagement", lang=209),
    dcf(0x013A, 0, "巡航进入最小油门比例", "高级功能设置", ChiajouKind.NUMBER, "%", emptyList(), 1.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=211, en="Min Throttle Ratio For Cruise Engagement", lang=210),
    dcf(0x0158, 0, "电池BMS类型", "电池管理", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "关闭"), ChiajouOption(1, "三元锂电池 "), ChiajouOption(2, "磷酸铁锂电池"), ChiajouOption(3, "铅酸电池")), 0.0, dt=0, rang=2, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=115, en="BMS Type", lang=114),
    dcf(0x0159, 0, "电池容量", "电池管理", ChiajouKind.NUMBER, "Ah", emptyList(), 30.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=255.0, pt=0, em=1.0, rd=true, wr=true, seq=116, en="Battery Capacity(AH)", lang=115),
    dcf(0x0B3F, 0, "复位电量", "电池管理", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=269, en="Z Reset SOC", lang=268),
    dcf(0x015A, 0, "电池满电电压", "电池管理", ChiajouKind.NUMBER, "V", emptyList(), 0.0, dt=0, rang=2, wk=10.0, wb=0.0, min=0.0, max=144.0, pt=1, em=0.1, rd=true, wr=true, seq=117, en="Battery Full Voltage", lang=116),
    dcf(0x00C2, 0, "MTPA设置", "MTPA弱磁设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "关闭"), ChiajouOption(1, "开启")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=4.0, pt=0, em=1.0, rd=true, wr=true, seq=83, en="MTPA Type", lang=82),
    dcf(0x0099, 0, "电机识别速度", "电机识别设置", ChiajouKind.NUMBER, "rpm", emptyList(), 50.0, dt=0, rang=2, wk=1.0, wb=0.0, min=200.0, max=500.0, pt=0, em=1.0, rd=true, wr=true, seq=79, en="Test Max Speed", lang=78),
    dcf(0x009B, 0, "电机参数识别电流", "电机识别设置", ChiajouKind.NUMBER, "A", emptyList(), 50.0, dt=0, rang=1, wk=1.0, wb=0.0, min=1.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=80, en="Identification Parameters Current", lang=79),
    dcf(0x00A0, 0, "电机旋转电流", "电机识别设置", ChiajouKind.NUMBER, "A", emptyList(), 50.0, dt=0, rang=1, wk=1.0, wb=0.0, min=1.0, max=100.0, pt=0, em=1.0, rd=true, wr=true, seq=81, en="Identification Rotate Current", lang=80),
)

private fun dcfPart4(): List<ChiajouDefinition> = listOf(
    dcf(0x0110, 0, "开关1功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=122, en="Switch1 Function", lang=121),
    dcf(0x0111, 0, "开关2功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=123, en="Switch2 Function", lang=122),
    dcf(0x0112, 0, "开关3功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=124, en="Switch3 Function", lang=123),
    dcf(0x0113, 0, "开关4功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=125, en="Switch4 Function", lang=124),
    dcf(0x0114, 0, "开关5功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=126, en="Switch5 Function", lang=125),
    dcf(0x0115, 0, "开关6功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=127, en="Switch6 Function", lang=126),
    dcf(0x0116, 0, "开关7功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=128, en="Switch7 Function", lang=127),
    dcf(0x0117, 0, "开关8功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=129, en="Switch8 Function", lang=128),
    dcf(0x0118, 0, "开关9功能选择", "输入功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车开关"), ChiajouOption(2, "倒车开关"), ChiajouOption(3, "低速开关"), ChiajouOption(4, "中速开关"), ChiajouOption(5, "高速开关"), ChiajouOption(6, "巡航模式开关"), ChiajouOption(7, "坐桶开关"), ChiajouOption(8, "P档开关"), ChiajouOption(9, "助力推行开关"), ChiajouOption(10, "边撑开关"), ChiajouOption(11, "充电开关"), ChiajouOption(12, "防盗开关"), ChiajouOption(13, "限速开关")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=50.0, pt=0, em=1.0, rd=true, wr=true, seq=130, en="Switch9 Function", lang=129),
    dcf(0x0101, 0, "开关自动映射功能使能", "输入功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=131, en="Auto Map Function Enable", lang=130),
    dcf(0x0109, 0, "风扇使能", "输出功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=143, en="Enable", lang=142),
    dcf(0x010A, 0, "OUT1使能", "输出功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=145, en="Enable", lang=144),
    dcf(0x010B, 0, "OUT1功能选择", "输出功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车灯控制"), ChiajouOption(2, "日行灯控制"), ChiajouOption(3, "风扇控制")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=146, en="Out1 Function", lang=145),
    dcf(0x010C, 0, "OUT2使能", "输出功能设置", ChiajouKind.SWITCH, "", emptyList(), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=1.0, pt=0, em=1.0, rd=true, wr=true, seq=147, en="Enable", lang=146),
    dcf(0x010D, 0, "OUT2功能选择", "输出功能设置", ChiajouKind.SELECT, "", listOf(ChiajouOption(0, "None"), ChiajouOption(1, "刹车灯控制"), ChiajouOption(2, "日行灯控制"), ChiajouOption(3, "风扇控制")), 0.0, dt=0, rang=1, wk=1.0, wb=0.0, min=0.0, max=10.0, pt=0, em=1.0, rd=true, wr=true, seq=148, en="Out2 Function", lang=147),
)

internal object ChiajouCatalog {
    /** 顺序即原版小程序的分组与组内顺序；最后两组是禁用动作。 */
    val definitions: List<ChiajouDefinition> =
        dcfPart1() + dcfPart2() + dcfPart3() + dcfPart4()

    val groups: List<ChiajouGroup> = definitions.groupBy { it.item.group }.map { (name, defs) ->
        ChiajouGroup(name, defs.map { it.item })
    }

    /** 界面键 -> 参数项。 */
    val items: Map<Int, ChiajouItem> = definitions.associate { it.item.key to it.item }

    /** 参数编号 -> 参数项（同 id 的位型参数有多项）。 */
    val byId: Map<Int, List<ChiajouItem>> = definitions.map { it.item }.groupBy { it.id }
}

private fun dcf(
    id: Int, bit: Int, name: String, group: String, kind: ChiajouKind, unit: String,
    options: List<ChiajouOption>, defaultValue: Double,
    dt: Int, rang: Int, wk: Double, wb: Double, min: Double, max: Double,
    pt: Int, em: Double, rd: Boolean, wr: Boolean, seq: Int, en: String, lang: Int,
): ChiajouDefinition {
    val safeWriteK = if (wk == 0.0) 1.0 else wk
    return ChiajouDefinition(
        item = ChiajouItem(id, bit, name, group, kind, unit, options, defaultValue),
        spec = ChiajouSpec(
            id = id, boolBit = bit, dataType = dt, rang = rang,
            readK = 1.0 / safeWriteK, readB = -wb / safeWriteK,
            writeK = safeWriteK, writeB = wb, min = min, max = max,
            pointEffective = pt, editMin = if (em > 0.0) em else 0.01,
            readable = rd, writable = wr, seq = seq, name = en,
            groupType = 1, langIndex = lang, unit = unit,
        ),
    )
}
