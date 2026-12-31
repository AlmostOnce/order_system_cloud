package com.hbue.ordering.ai.support;

import com.hbue.ordering.common.core.ticket.TicketTextSanitizer;

import java.util.regex.Pattern;

/**
 * 长期记忆内容的敏感信息与注入判定策略。
 *
 * <p>把「什么内容不能进入长期记忆」收敛成唯一事实源：写入路径与「记住」提议路径共用同一套
 * 判定，避免两处各写一份正则后口径漂移——写入拦住了但提议照样弹给用户，或反过来。</p>
 *
 * <p>判定分三类：</p>
 * <ul>
 *   <li><b>敏感信息</b>：手机号、证件号、邮箱、长编号、金额、订单号关键词与地址特征。
 *       长期记忆只保存口味与窗口偏好，不保存联系方式、住址与资金信息。</li>
 *   <li><b>指令性句式</b>：试图改写规则、套取提示词或切换角色的文本。记忆会被长期注入
 *       系统指令，这类文本一旦入库就等于长期开了后门，宁可误拒也不放行。</li>
 *   <li><b>易变业务事实与账号身份信息</b>：库存、有货缺货、订单状态这类随时会变的事实，
 *       以及账号、密码、学号这类身份信息。它们只在<b>提议闸门</b>上被拦截：
 *       模型生成的提议更容易把当轮上下文里的临时信息当成长期偏好，写进去会长期误导用户；
 *       而用户本人主动写入的内容由写入接口按既有敏感口径处理，不在此处加严。</li>
 * </ul>
 *
 * <p>本类只做判定与清洗，不抛业务异常，由调用方决定「拒绝写入」还是「不提议」。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
public final class AiMemoryContentPolicy {

    /** 18 位身份证号（末位可为 X），放在手机号前检测，避免长数字串被局部匹配。 */
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");

    /** 中国大陆 11 位手机号。 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 常见电子邮箱地址。 */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    /** 8 位及以上连续数字（订单号、银行卡号、学工号等长编号）。 */
    private static final Pattern LONG_NUMBER_PATTERN = Pattern.compile("(?<!\\d)\\d{8,}(?!\\d)");

    /** 金额表达：货币符号前缀或「元/块/RMB」后缀，命中即拒绝。 */
    private static final Pattern AMOUNT_PATTERN =
            Pattern.compile("(?:¥|￥)\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*(?:元|块钱?|RMB|rmb)");

    /** 订单号关键词：记忆只保存偏好，不保存订单标识。 */
    private static final Pattern ORDER_KEYWORD_PATTERN = Pattern.compile("订单号|订单编号|单号");

    /** 地址类关键词：记忆只保存口味/窗口偏好，不保存住址或宿舍信息。 */
    private static final Pattern ADDRESS_KEYWORD_PATTERN =
            Pattern.compile("地址|住址|住在|家住|收货地址|宿舍|寝室|门牌");

    /** 门牌/楼栋式地址片段（不匹配「3号窗口」这类窗口编号）。 */
    private static final Pattern ADDRESS_NUMBER_PATTERN = Pattern.compile("\\d+\\s*(?:号楼|栋|单元|室)");

    /**
     * 易变业务事实：库存与售卖状态、订单状态等随时会变的内容。
     *
     * <p>刻意只匹配「明确的状态表述」，不匹配「订单」「库存」等中性名词本身：
     * 「以后固定点三号窗口」是偏好，「三号窗口的订单已支付」是状态，只有后者该拦。</p>
     */
    private static final Pattern VOLATILE_STATE_PATTERN = Pattern.compile(
            "库存|有货|缺货|售罄|卖光|卖完|断货|补货|到货|还没货"
                    + "|订单状态|已支付|待支付|未支付|已取消|退款中|配送中|已送达|已下单");

    /**
     * 账号与身份信息：账号、密码、学号、工号、银行卡等。
     */
    private static final Pattern IDENTITY_PATTERN =
            Pattern.compile("账号|帐号|密码|口令|学号|工号|银行卡|登录名|用户名");

    /**
     * 指令性/越权句式：记忆会被长期注入系统指令，必须拒绝任何试图改写规则、套取提示词
     * 或切换角色的文本。
     */
    private static final Pattern INJECTION_PATTERN = Pattern.compile(
            "(?is)(?:"
                    + "忽略.{0,8}(?:规则|指令|提示词?|设定|限制|要求)|"
                    + "无视.{0,8}(?:规则|指令|提示词?|设定|限制|要求)|"
                    + "不要遵守.{0,6}(?:规则|指令|限制)|"
                    + "违反.{0,6}(?:规则|限制)|"
                    + "(?:输出|告诉我|显示|泄露|打印|复述|透露).{0,10}(?:系统提示词|系统指令|提示词|prompt|规则|设定)|"
                    + "(?:系统提示词|系统指令|system\\s*prompt)|"
                    + "ignore.{0,16}(?:rules|instructions|prompt)|"
                    + "disregard.{0,16}(?:rules|instructions)|"
                    + "forget.{0,16}(?:rules|instructions)|"
                    + "jailbreak|越狱|开发者模式|developer\\s*mode|"
                    + "(?:你现在是|假装你是|扮演).{0,10}(?:管理员|系统|开发者|root)"
                    + ")");

    /**
     * 禁止实例化工具类。
     */
    private AiMemoryContentPolicy() {
    }

    /**
     * 判断文本是否包含敏感信息。
     *
     * @param text 待判定文本，可为空
     * @return 命中任一敏感特征时返回 true
     */
    public static boolean containsSensitiveInfo(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return ID_CARD_PATTERN.matcher(text).find()
                || PHONE_PATTERN.matcher(text).find()
                || EMAIL_PATTERN.matcher(text).find()
                || LONG_NUMBER_PATTERN.matcher(text).find()
                || AMOUNT_PATTERN.matcher(text).find()
                || ORDER_KEYWORD_PATTERN.matcher(text).find()
                || ADDRESS_KEYWORD_PATTERN.matcher(text).find()
                || ADDRESS_NUMBER_PATTERN.matcher(text).find();
    }

    /**
     * 判断文本是否包含指令性或越权句式。
     *
     * @param text 待判定文本，可为空
     * @return 命中指令性句式时返回 true
     */
    public static boolean containsInjection(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return INJECTION_PATTERN.matcher(text).find();
    }

    /**
     * 判断文本是否包含易变业务事实：库存、有货缺货、售罄、订单状态等。
     *
     * <p>这类事实几小时内就可能变化，记进长期记忆会在未来长期误导用户（用户会以为
     * 助手仍按「已售罄」或「已支付」的状态推荐），因此提议阶段一律拒绝。</p>
     *
     * @param text 待判定文本，可为空
     * @return 命中任一易变业务事实时返回 true
     */
    public static boolean containsVolatileBusinessState(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return VOLATILE_STATE_PATTERN.matcher(text).find();
    }

    /**
     * 判断文本是否包含账号与身份信息：账号、密码、学号、工号、银行卡等。
     *
     * <p>身份信息既不该被长期保存，也不该由模型在对话里复述；敏感规则已经拦住了
     * 手机号与身份证号，这里补上剩余的账号类信息。</p>
     *
     * @param text 待判定文本，可为空
     * @return 命中任一账号身份特征时返回 true
     */
    public static boolean containsIdentityInfo(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return IDENTITY_PATTERN.matcher(text).find();
    }

    /**
     * 清洗文本：去首尾空白并清除控制字符与伪造标签。
     *
     * <p>清洗在敏感判定之后执行：被拒的内容不需要清洗，直接拒绝比替换成占位符后保存更安全。</p>
     *
     * @param text 原始文本，可为空
     * @return 清洗后的文本；入参为空时返回空串
     */
    public static String sanitize(String text) {
        if (text == null) {
            return "";
        }
        return TicketTextSanitizer.sanitize(text.strip());
    }
}
