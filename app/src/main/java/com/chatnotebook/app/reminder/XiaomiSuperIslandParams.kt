package com.chatnotebook.app.reminder

import android.content.Context
import android.graphics.drawable.Icon
import android.os.Bundle
import com.chatnotebook.app.R
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 超级岛展示所需的三段文案，常驻提醒与到点提醒共用。 */
internal data class XiaomiIslandContent(
    /** 提醒时间，如 `14:30`，跨天时为 `明日 00:01`。 */
    val frontTitle: String,
    /** 会话标题。 */
    val title: String,
    /** 提醒正文。 */
    val content: String,
)

/**
 * 小米超级岛（HyperOS 3 焦点通知）的通知参数，按官方 `miui.focus.param` 结构生成。
 * 这里只做纯构建，不读写系统状态，便于单元测试校验字段与转义。
 */
internal object XiaomiSuperIslandParams {
    /** 焦点通知参数的 extras 键。 */
    const val EXTRA_PARAM = "miui.focus.param"

    /** 岛图片的 extras 键，值是 [Bundle]，其中键为 [PIC_KEY]。 */
    const val EXTRA_PICS = "miui.focus.pics"

    /** `param_v2` 引用图片时使用的键名，需与图片 Bundle 的键一致。 */
    const val PIC_KEY = "island_icon"

    /** 常驻提醒 12 小时不超时，覆盖跨夜驻留；真实生命周期仍由前台服务控制。 */
    const val ONGOING_TIMEOUT_MS = 12 * 60 * 60 * 1000L

    // 默认值也写出，保证系统能读到完整的固定字段；空值字段直接省略。
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    /** 生成 `param_v2` JSON。[ongoing] 为 true 时按常驻提醒生成：不自动展开、可更新、长时驻留。 */
    fun build(content: XiaomiIslandContent, ongoing: Boolean): String =
        json.encodeToString(
            IslandParam(
                ParamV2(
                    baseInfo = BaseInfo(title = content.title, content = content.content),
                    bigIslandArea = BigIslandArea(
                        imageTextInfoLeft = ImageTextInfo(
                            textInfo = TextInfo(
                                frontTitle = content.frontTitle,
                                title = content.title,
                                content = content.content,
                            ),
                        ),
                    ),
                    paramIsland = ParamIsland(
                        islandTimeout = if (ongoing) ONGOING_TIMEOUT_MS else null,
                    ),
                    islandFirstFloat = !ongoing,
                    enableFloat = !ongoing,
                    updatable = ongoing,
                ),
            ),
        )

    /** 组装写入通知 extras 的全部岛参数：JSON 参数与应用图标。 */
    fun extras(context: Context, content: XiaomiIslandContent, ongoing: Boolean): Bundle =
        Bundle().apply {
            putString(EXTRA_PARAM, build(content, ongoing))
            putBundle(
                EXTRA_PICS,
                Bundle().apply {
                    putParcelable(PIC_KEY, Icon.createWithResource(context, R.mipmap.ic_launcher))
                },
            )
        }
}

@Serializable
internal data class IslandParam(
    @SerialName("param_v2") val paramV2: ParamV2,
)

@Serializable
internal data class ParamV2(
    val protocol: Int = 1,
    val islandProperty: Int = 1,
    val baseInfo: BaseInfo,
    val bigIslandArea: BigIslandArea,
    @SerialName("param_island") val paramIsland: ParamIsland,
    val islandFirstFloat: Boolean,
    val enableFloat: Boolean,
    val updatable: Boolean,
    val filterWhenNoPermission: Boolean = false,
)

@Serializable
internal data class BaseInfo(
    val title: String,
    val content: String,
)

@Serializable
internal data class BigIslandArea(
    val type: Int = 1,
    val imageTextInfoLeft: ImageTextInfo,
)

@Serializable
internal data class ImageTextInfo(
    val type: Int = 2,
    val pic: String = XiaomiSuperIslandParams.PIC_KEY,
    val textInfo: TextInfo,
)

@Serializable
internal data class TextInfo(
    val frontTitle: String,
    val title: String,
    val content: String,
    val useHighLight: Boolean = false,
)

@Serializable
internal data class ParamIsland(
    val islandTimeout: Long? = null,
    val dismissIsland: Boolean = false,
)
