package com.hbue.ordering.common.core.nickname;

import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Locale;

/**
 * 昵称规则工具：输入清洗、黑名单规范化、快照截断与处置标记名生成。
 *
 * <p>违规昵称处置方案（NICKNAME_MODERATION_PLAN）的字符串口径唯一来源。放在
 * common-core 是因为三条业务线共用同一份实现：user-service 负责录入与校验，
 * comment-service 发布评论/评价时按同一规则截断昵称快照，notification-service
 * 的聊天消息同样落昵称快照。各处自己实现会出现"同一昵称三个库不一样"的口径漂移。</p>
 *
 * <p>三个核心口径：</p>
 * <ul>
 * <li><b>clean</b>：用户输入侧唯一入口。只删除空白与不可见字符，不做其它改写——
 *     "输入时去掉"比"校验时拒绝"体验好，也让黑名单少掉"加空格绕过"一类变体。</li>
 * <li><b>normalize</b>：黑名单匹配专用。NFKC 归一 + 删空白 + 小写，与清洗共用删除
 *     规则但额外做全角/兼容字符归一，保证「代 刷」「代刷」「ＤＡＩＳＨＵＡ」命中同一词条。</li>
 * <li><b>snapshot</b>：落库快照截断，按码点而非 UTF-16 单元。{@code String.substring}
 *     数 UTF-16 单元，emoji（代理对）会被劈开落库成乱码；MySQL VARCHAR 数码点，
 *     两侧必须同口径。</li>
 * </ul>
 *
 * @author order-system
 * @date 2026-12-03
 */
public final class NicknameRules {

    /**
     * 用户自助昵称的码点上限（注册与本人改昵称共用）。
     *
     * <p>处置名可以到 81 字，但用户输入仍限 64——不对称是刻意的：放开到 128 后，
     * 用户就能伪造「某某#a3f9c2e17b4d8065」式的官方处置标记冒充他人。</p>
     */
    public static final int USER_MAX_CODEPOINTS = 64;

    /**
     * 用户自助昵称的码点下限。
     */
    public static final int USER_MIN_CODEPOINTS = 2;

    /**
     * 昵称快照列宽（comments/window_reviews/review_discussion/sender_name），
     * 与迁移 V8/V13 的 VARCHAR(128) 一致。
     */
    public static final int SNAPSHOT_MAX_CODEPOINTS = 128;

    /**
     * 处置标记分隔符。选 {@code #} 是为了与普通昵称天然区分且输入直观。
     */
    public static final String TAG_SEPARATOR = "#";

    /**
     * 处置标记的随机 hex 长度（64 bit 随机空间，实际量级可视为不碰撞）。
     */
    public static final int TAG_HASH_LENGTH = 16;

    /**
     * 处置标记正则：以 '#' + 16 位小写 hex 结尾即视为系统处置名形态。
     */
    private static final String TAG_SUFFIX_REGEX = "#[0-9a-f]{16}$";

    /**
     * 随机数源：标记 hash 必须不可预测，不能用 Math.random。
     */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private NicknameRules() {
        // 纯静态工具类，禁止实例化。
    }

    /**
     * 用户输入侧清洗：删除全部空白与不可见字符，其余字符原样保留。
     *
     * <p>不能用 {@code replaceAll("\\s+", "")}：Java 的 \s 默认不含全角空格
     * U+3000 与不换行空格 U+00A0，用户敲一个全角空格就能绕过长度校验与黑名单。
     * 这里按码点逐个判断：Java 空白 + Unicode 空白字符 + 显式零宽字符集合。</p>
     *
     * @param raw 用户原始输入，null 按空串处理
     * @return 清洗后的昵称；纯空白输入返回空串（调用方据此给 400）
     */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(raw.length());
        raw.codePoints().forEach(cp -> {
            // isWhitespace 覆盖半角空格/制表/换行/换页；isSpaceChar 额外覆盖
            // 全角空格 U+3000 与不换行空格 U+00A0；零宽字符两个谓词都不认，单独列出。
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) || isInvisibleChar(cp)) {
                return;
            }
            builder.appendCodePoint(cp);
        });
        return builder.toString();
    }

    /**
     * 黑名单规范化：NFKC 归一 + 删空白/不可见 + 小写。
     *
     * <p>顺序固定：先 NFKC 再删空白。NFKC 会把全角空格 U+3000 变成半角 U+0020，
     * 顺序颠倒的话全角空格要单独再处理一遍。词条入库与昵称校验必须共用本函数，
     * 否则「代 刷」入的词条匹配不到「代刷」的输入。</p>
     *
     * @param raw 原始昵称或词条
     * @return 规范化后的匹配键
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        // NFKC：全角字母数字转半角、兼容字符归一、U+3000 归一为 U+0020。
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        return clean(nfkc).toLowerCase(Locale.ROOT);
    }

    /**
     * 昵称快照截断：按码点截到 {@link #SNAPSHOT_MAX_CODEPOINTS}，不劈开代理对。
     *
     * <p>评论/评价/聊天落 {@code author_name}/{@code sender_name} 快照前的唯一入口。
     * 旧实现用 {@code substring(0, min(64, length()))} 数 UTF-16 单元：emoji 算 2，
     * 既会误截短昵称，也可能把代理对劈成无法显示的乱码。</p>
     *
     * @param authorName 待落库的昵称（null 按空串处理）
     * @return 截断后的快照值
     */
    public static String snapshot(String authorName) {
        if (authorName == null || authorName.isEmpty()) {
            return "";
        }
        if (authorName.codePointCount(0, authorName.length()) <= SNAPSHOT_MAX_CODEPOINTS) {
            return authorName;
        }
        // 找到第 SNAPSHOT_MAX_CODEPOINTS 个码点的结束位置再截，保证代理对完整。
        int index = authorName.offsetByCodePoints(0, SNAPSHOT_MAX_CODEPOINTS);
        return authorName.substring(0, index);
    }

    /**
     * 判断昵称是否形如系统处置名（'#' + 16 位小写 hex 结尾）。
     *
     * <p>用户自助改昵称命中此形态一律拒绝：64 字以内也能伪造「某某#a3f9c2e17b4d806」，
     * 放行会让用户冒充已被处置的账号或伪造官方标记。</p>
     *
     * @param nickname 待检查的昵称
     * @return true 表示形如处置名，应拒绝用户自助设置
     */
    public static boolean looksLikeTaggedName(String nickname) {
        return nickname != null && nickname.matches(".*" + TAG_SUFFIX_REGEX);
    }

    /**
     * 生成处置名：原名剥掉旧标记后完整保留，再拼 '#' + 新的 16 位随机 hex。
     *
     * <p>原名一个字都不动——"挂标记"而不是"改写"，管理员和举报人一眼能对上号。
     * 若原名本身已带 {@code #16位hex} 后缀（重复处置场景），先剥掉再拼新后缀，
     * 避免标记越滚越长。</p>
     *
     * @param original 原昵称（调用方已按处置语义确认不再校验 64 上限）
     * @return 形如「原名#a3f9c2e17b4d8065」的处置名
     */
    public static String buildTaggedName(String original) {
        String base = stripTagSuffix(original == null ? "" : original);
        return base + TAG_SEPARATOR + randomTagHash();
    }

    /**
     * 剥掉昵称末尾的处置标记后缀（若有）。
     *
     * @param nickname 原昵称
     * @return 不带处置标记的裸名
     */
    public static String stripTagSuffix(String nickname) {
        if (nickname == null) {
            return "";
        }
        return nickname.replaceFirst(TAG_SUFFIX_REGEX, "");
    }

    /**
     * 生成 16 位小写十六进制随机标记（8 字节 SecureRandom）。
     *
     * @return 形如「a3f9c2e17b4d8065」的标记
     */
    private static String randomTagHash() {
        byte[] bytes = new byte[TAG_HASH_LENGTH / 2];
        SECURE_RANDOM.nextBytes(bytes);
        StringBuilder builder = new StringBuilder(TAG_HASH_LENGTH);
        for (byte b : bytes) {
            // %02x 输出小写两位 hex，负数字节同样补足两位。
            builder.append(String.format("%02x", b));
        }
        return builder.toString();
    }

    /**
     * 是否为不可见字符：零宽连接符、零宽空格与字节序标记。
     *
     * <p>这些字符肉眼不可见但参与唯一索引与黑名单匹配，必须清洗掉，
     * 否则「代刷」与「代\u200B刷」会被当成两个昵称。</p>
     *
     * @param codePoint 码点
     * @return true 表示应删除
     */
    private static boolean isInvisibleChar(int codePoint) {
        return codePoint == 0x200B || codePoint == 0x200C
                || codePoint == 0x200D || codePoint == 0xFEFF;
    }
}
