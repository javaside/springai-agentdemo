package io.github.javaside.springai.codetui.agent.media;

/**
 * 一家 provider 的图像投递规格：<b>出站长边上限</b> + <b>视觉 token 估算口径</b>。
 *
 * <p><b>为什么要分家</b>：原实现用 Anthropic 的 {@code 宽×高/750} 估算<b>所有</b> provider。
 * 对 DeepSeek 实测高估 3.6 倍（同一张 2442×1146 截图：旧公式 3731、真机约 1000），于是
 * {@code MAX_REQUEST_TOKENS} 实际只放得下 3 张图而本可放 6 张。高估看似安全，实际是
 * <b>白白限制功能</b>——用户会感到「额度太少」，而这与真实成本无关。
 *
 * <p>长边上限同理：各家官方能接受的分辨率差别很大（DeepSeek 约 1300 自行缩放、Anthropic
 * 标准档 1568、OpenAI high detail 2048、通义 8K）。统一按 1568 缩放，对前者是白缩、
 * 对后两者是净丢细节（截图小字会糊）。
 *
 * <p><b>数据可信度分级</b>（改数字前先看这里）：
 * <ul>
 *   <li>{@link #DEEPSEEK} —— 本机真机实测（2026-09-21，deepseek-v4-flash-vision-exp）；</li>
 *   <li>{@link #ANTHROPIC} / {@link #OPENAI} / {@link #QWEN} —— 官方文档公式，<b>未实测</b>；</li>
 *   <li>{@link #GEMINI} —— 官方文档公式（768×768 tile 制），<b>未实测</b>；</li>
 *   <li>{@link #CONSERVATIVE} —— 口径未知者的兜底（智谱官方未公布图像 token 规则、
 *       opencode-go 等网关后面挂的模型混杂），沿用旧公式并保持 1568。</li>
 * </ul>
 *
 * <p><b>不是安全边界</b>：本类只用于「估算成本、决定发几张」，真正的硬约束在
 * {@link ImagePreparer#MAX_BYTES}（字节）与 {@link ImagePreparer#MAX_PIXELS}（防解码 OOM）。
 * 估算口径变化不应影响图片能否发出的判定。
 */
public enum ImageProfile {

    /**
     * DeepSeek 视觉（真机实测）。
     *
     * <p>实测数据（同宽高比，仅改分辨率）：
     * <pre>
     *   100x80    → 226 token（极小图被放大到下限）
     *   400x300   → 226
     *   800x600   → 349
     *   1200x900  → 694
     *   1600x1200 → 1033
     *   2442x1146 → 1000（封顶量级）
     * </pre>
     * 即：小于约 544×544 放大到下限，超过约 1300×1300 后不再涨，单图封顶约 1024。
     * 长边取 1300——<b>与官方缩放目标一致，多发像素不会换来更多 token 上涨空间</b>，
     * 但保留到 1300 比 1568 更贴近 provider 实际处理尺寸（减少一次有损重编码）。
     */
    DEEPSEEK(1300) {
        private static final long FLOOR_TOKENS = 226L;
        private static final long CEIL_TOKENS = 1024L;
        /** 实测拟合：token 与「缩放后像素数」近似成正比，比例约 1/1000（800×600=480k → 349+226）。 */
        private static final long PIXELS_PER_TOKEN = 2_400L;

        @Override
        public long estimateTokens(int width, int height) {
            long pixels = (long) width * height;
            // 极小图：provider 会放大到下限，成本恒为下限
            if (width < 544 && height < 544) return FLOOR_TOKENS;
            long byArea = FLOOR_TOKENS + pixels / PIXELS_PER_TOKEN;
            return Math.min(CEIL_TOKENS, byArea);
        }
    },

    /**
     * Anthropic Claude：官方公式 {@code ⌈w/28⌉ × ⌈h/28⌉}，标准档长边 1568、单图上限 1568 token。
     * （高分辨率档 4.7+ 为 2576 / 4784，本项目未接入该档，故不启用。）
     */
    ANTHROPIC(1568) {
        private static final long CAP = 1568L;

        @Override
        public long estimateTokens(int width, int height) {
            long patches = (long) ceilDiv(width, 28) * ceilDiv(height, 28);
            return Math.min(CAP, patches);
        }
    },

    /**
     * OpenAI 通路：{@code ⌈宽/32⌉ × ⌈高/32⌉ × 1.2}，按<b>原始像素</b>直接算，不做缩放。
     *
     * <p><b>公式来自真机实测，不是官方文档</b>（务必看清这条，别照官方文档"纠正"回去）：
     * 本项目的 {@code OPENAI_BASE_URL} 通常指向第三方聚合网关，其计费实现与 OpenAI 官方
     * {@code base + 512px分块×tile} 不同。三款模型（gpt-6-astra / 5.6-sol / 5.5）实测一致，
     * 6 个数量级误差 ≤1 token：
     * <pre>
     *   32x32     →     2（公式 1）        256x256   →    77（公式 76）
     *   64x64     →     5（公式 4）        800x600   →   571（公式 570）
     *   128x128   →    20（公式 19）      2442x1146 →  3327（公式 3326）
     *   4000x3000 → 14101（公式 14100）
     * </pre>
     *
     * <p><b>为什么必须用实测值</b>：官方口径在本通路会<b>低估</b>——2048×961 官方算 1190、
     * 实测 2381（差 2 倍）；4000×3000 官方 1470、实测 14101（差 9.6 倍）。低估比高估危险：
     * 预算判定过松，请求真发出去才发现超支；高估只是少发图、功能受限。
     *
     * <p><b>换端点要重测</b>：若改用 OpenAI 官方端点（api.openai.com），本档需按官方
     * {@code base + tile} 口径重新校准，否则会反向高估。
     */
    OPENAI(2048) {
        /** 32×32 分块。 */
        private static final int PATCH = 32;
        /** 每分块 1.2 token。 */
        private static final double TOKENS_PER_PATCH = 1.2;

        @Override
        public long estimateTokens(int width, int height) {
            long patches = ceilDiv(width, PATCH) * ceilDiv(height, PATCH);
            // 向上取整而非四舍五入：实测值与真实值之间有 0~1 的取整噪声，
            // 预算场景里宁可略高一点——低估会让判定过松、请求发出去才超支。
            return (long) Math.ceil(patches * TOKENS_PER_PATCH);
        }
    },

    /**
     * 通义千问 VL：官方公式 {@code w̄×h̄ / token_pixels + 2}，Qwen3 系 token_pixels = 32×32。
     *
     * <p>长边取 2048 而非官方推荐的 8K：provider 会先把图缩到 {@code max_pixels}
     * （Qwen3 系默认 2,621,440）再计费，<b>发超过该像素数的部分不会带来任何额外信息</b>，
     * 只会白增上传体积。2048×1152 ≈ 2.36M 已接近该默认上限。
     */
    QWEN(2048) {
        private static final long TOKEN_PIXELS = 32L * 32L;
        /** Qwen3 系默认 max_pixels：超过即由 provider 等比缩小，故估算须先做同样缩放。 */
        private static final long DEFAULT_MAX_PIXELS = 2_621_440L;

        @Override
        public long estimateTokens(int width, int height) {
            long pixels = (long) width * height;
            if (pixels > DEFAULT_MAX_PIXELS) {
                double k = Math.sqrt((double) DEFAULT_MAX_PIXELS / pixels);
                pixels = (long) (width * k) * (long) (height * k);
            }
            return pixels / TOKEN_PIXELS + 2;
        }
    },

    /**
     * 智谱 GLM：{@code min(6086, max(18, ⌈宽/28⌉ × ⌈高/28⌉))}，28×28 分块。
     *
     * <p>与 Anthropic 同为 28×28 分块（GLM 系沿用该视觉编码口径），多一条 <b>18 的地板</b>
     * 与 <b>6086 的封顶</b>。
     *
     * <p><b>数据来自真机实测</b>（glm-4.6v，已扣除文本基线 7）：
     * <pre>
     *   100x100  →    18（地板）      560x560   →   402
     *   200x200  →    51             1000x1000 →  1298
     *   336x336  →   146             2000x2000 →  5043
     *   3000x3000 → 6086（封顶）      4000x4000 →  6086
     * </pre>
     * 15 个测点误差均 ≤54（约 4%），方向偏<b>高估</b>——预算场景安全。
     *
     * <p><b>官方未公布该公式</b>，本档由实测拟合得出；换模型系列（如 GLM-5V）建议重测。
     */
    ZHIPU(1568) {
        /** 小图地板：极小的图也会占这么多视觉 token。 */
        private static final long FLOOR = 18L;
        /** 单图封顶：超大图不再线性增长。 */
        private static final long CAP = 6086L;

        @Override
        public long estimateTokens(int width, int height) {
            long patches = ceilDiv(width, 28) * ceilDiv(height, 28);
            return Math.min(CAP, Math.max(FLOOR, patches));
        }
    },

    /**
     * Gemini：官方 {@code image-understanding} 文档口径（2026-12-22 核实），<b>未实测</b>。
     *
     * <p>两边都 ≤384px 的图固定 258 token；更大的图按
     * {@code crop = floor(min(w,h) / 1.5)} 切成 768×768 的 tile，每 tile 258。
     * 官方例：960×540 → crop 360 → 3×2 = 6 tile → 1548 token。
     *
     * <p><b>长边取 2048 的依据</b>：16:9 截图在 2048×1152 时 crop 恰为 768，每个 tile 原生 1:1 进模型；
     * 再放大 crop 就超过 768，服务端会把每个 tile <b>缩小</b>进 768×768——多发像素不换细节，只多传字节。
     * 与 OpenAI / 通义同档，截图小字可读性优先。
     */
    GEMINI(2048) {
        /** 单 tile（或小图整张）的固定 token 数。 */
        private static final long TILE_TOKENS = 258L;
        /** 小图阈值：两边都不超过它即按整张一个 tile 计。 */
        private static final int SMALL_EDGE = 384;

        @Override
        public long estimateTokens(int width, int height) {
            if (width <= SMALL_EDGE && height <= SMALL_EDGE) return TILE_TOKENS;
            long crop = Math.max(1L, (long) (Math.min(width, height) / 1.5));
            return ceilDiv(width, crop) * ceilDiv(height, crop) * TILE_TOKENS;
        }
    },

    /**
     * 口径未知的兜底（网关模型混杂、真实后端不确定）。
     *
     * <p>沿用旧公式 {@code 宽×高/750} 并保持 1568——这里是<b>真的没有依据</b>，
     * 宁可少发也不冒「上传后被拒/超限」的风险。与「对已知 provider 高估」性质不同：
     * 那是有依据却算错，这是没依据只能保守。
     */
    CONSERVATIVE(1568) {
        @Override
        public long estimateTokens(int width, int height) {
            return Math.max(1L, (long) width * height / 750L);
        }
    };

    private final int maxEdge;

    ImageProfile(int maxEdge) {
        this.maxEdge = maxEdge;
    }

    /** 出站长边上限：超过即等比缩小（{@link ImagePreparer#fit}）。 */
    public int maxEdge() {
        return maxEdge;
    }

    /**
     * 估算该尺寸图的视觉 token。<b>仅用于预算与统计，不是能否发出的判定。</b>
     *
     * @param width  缩放后的实际出站宽
     * @param height 缩放后的实际出站高
     * @return 估算 token（恒为正）
     */
    public long estimateTokens(int width, int height) {
        throw new UnsupportedOperationException("每个档位都必须覆写");
    }

    private static long ceilDiv(long a, long b) {
        return (a + b - 1) / b;
    }

    /**
     * 按 provider id 选档。<b>未知一律 {@link #CONSERVATIVE}</b>——与 {@code VisionModels}
     * 的「未知判不支持」同一取舍方向：宁可保守，也不要因猜错而多发。
     *
     * @param providerId provider 稳定 id（见 {@code LlmProvider#id()}）；可空
     */
    public static ImageProfile forProvider(String providerId) {
        if (providerId == null || providerId.isBlank()) return CONSERVATIVE;
        return switch (providerId.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "deepseek" -> DEEPSEEK;
            case "anthropic" -> ANTHROPIC;
            case "openai" -> OPENAI;
            case "qwen" -> QWEN;
            case "zhipu" -> ZHIPU;
            case "gemini" -> GEMINI;
            default -> CONSERVATIVE;
        };
    }
}
