package com.hbue.ordering.product.api.support;

import java.text.Normalizer;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 跨服务共享的受控口味词表与规格归一化规则。
 *
 * <p>推荐、搜索、AI 查询理解与商品快照都依赖同一套口味编码：任何一方单独维护词表都会出现
 * 「模型输出一个服务不认识、索引里却存着另一个」的漂移，导致排除条件失效或推荐画像失真。
 * 因此这里只保留人工确认过的常见口味别名，未知商家自由文本一律忽略，不做猜测。</p>
 *
 * <p>编码由「维度:取值」构成，例如 {@code SPICE:NONE}、{@code FLAVOR:LIGHT}；
 * {@link #VERSION} 在词表语义或别名变化时递增，调用方缓存查询理解结果时用其判断缓存值是否仍可复用，
 * 避免旧缓存里出现已下线或已改义的标签。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public final class TasteTagVocabulary {

    /**
     * 词表版本号。
     *
     * <p>修改受控编码、别名或维度规则时必须同步递增；搜索服务的意图缓存会校验该版本，
     * 版本不一致时缓存视为失效并重新调用查询理解。只是调整注释或排序不需要变更版本。</p>
     */
    public static final String VERSION = "taste-vocab-v1";

    /**
     * 辣度维度别名到受控编码的映射。
     */
    private static final Map<String, String> SPICE = Map.ofEntries(
            Map.entry("不辣", "SPICE:NONE"), Map.entry("免辣", "SPICE:NONE"), Map.entry("微辣", "SPICE:LIGHT"),
            Map.entry("少辣", "SPICE:LIGHT"), Map.entry("小辣", "SPICE:LIGHT"), Map.entry("中辣", "SPICE:MEDIUM"),
            Map.entry("正常辣", "SPICE:MEDIUM"), Map.entry("特辣", "SPICE:HOT"), Map.entry("重辣", "SPICE:HOT"),
            Map.entry("爆辣", "SPICE:HOT"));

    /**
     * 糖度维度别名到受控编码的映射。
     */
    private static final Map<String, String> SUGAR = Map.ofEntries(
            Map.entry("无糖", "SUGAR:NONE"), Map.entry("不加糖", "SUGAR:NONE"), Map.entry("少糖", "SUGAR:LOW"),
            Map.entry("微糖", "SUGAR:LOW"), Map.entry("半糖", "SUGAR:HALF"), Map.entry("正常糖", "SUGAR:REGULAR"),
            Map.entry("标准糖", "SUGAR:REGULAR"), Map.entry("全糖", "SUGAR:REGULAR"));

    /**
     * 温度维度别名到受控编码的映射。
     */
    private static final Map<String, String> TEMPERATURE = Map.ofEntries(
            Map.entry("热", "TEMP:HOT"), Map.entry("温", "TEMP:WARM"), Map.entry("常温", "TEMP:ROOM"),
            Map.entry("去冰", "TEMP:NO_ICE"), Map.entry("少冰", "TEMP:LESS_ICE"), Map.entry("正常冰", "TEMP:REGULAR_ICE"),
            Map.entry("多冰", "TEMP:MORE_ICE"));

    /**
     * 只有这些明确的口味组名才允许把选项解释为风味标签。
     */
    private static final Set<String> FLAVOR_GROUPS = Set.of("口味", "风味", "酱料", "酱汁", "蘸料", "口味选择");

    /**
     * 风味维度别名到受控编码的映射。
     */
    private static final Map<String, String> FLAVOR = Map.ofEntries(
            Map.entry("原味", "FLAVOR:ORIGINAL"), Map.entry("清淡", "FLAVOR:LIGHT"),
            Map.entry("香辣", "FLAVOR:AROMATIC_SPICY"), Map.entry("酸辣", "FLAVOR:SOUR_SPICY"),
            Map.entry("麻辣", "FLAVOR:NUMBING_SPICY"), Map.entry("蒜香", "FLAVOR:GARLIC"),
            Map.entry("葱香", "FLAVOR:SCALLION"), Map.entry("酱香", "FLAVOR:SAUCE"),
            Map.entry("咖喱", "FLAVOR:CURRY"), Map.entry("孜然", "FLAVOR:CUMIN"),
            Map.entry("黑椒", "FLAVOR:BLACK_PEPPER"), Map.entry("椒盐", "FLAVOR:SALT_PEPPER"),
            Map.entry("五香", "FLAVOR:FIVE_SPICE"), Map.entry("烧烤", "FLAVOR:BARBECUE"),
            Map.entry("番茄", "FLAVOR:TOMATO"), Map.entry("酸甜", "FLAVOR:SWEET_SOUR"),
            Map.entry("芝士", "FLAVOR:CHEESE"), Map.entry("咸蛋黄", "FLAVOR:SALTED_EGG_YOLK"));

    /**
     * 全部受控编码的只读集合；用有序集合保证 Prompt 词表与测试断言顺序稳定。
     */
    private static final Set<String> ALL_TAGS;

    static {
        Set<String> tags = new TreeSet<>();
        tags.addAll(SPICE.values());
        tags.addAll(SUGAR.values());
        tags.addAll(TEMPERATURE.values());
        tags.addAll(FLAVOR.values());
        ALL_TAGS = Collections.unmodifiableSet(new LinkedHashSet<>(tags));
    }

    /**
     * 工具类不允许实例化。
     */
    private TasteTagVocabulary() {
    }

    /**
     * 依据组名先确定语义维度，再匹配有限的受控别名。
     *
     * <p>规则保持既有推荐画像归一化行为不变：口味组里的「微辣」仍映射到辣度维度；
     * 未收录的组名或选项一律返回 {@code null}，避免把两个商家偶然同名的自由文本
     * 解释成相同偏好。</p>
     *
     * @param groupName  规格组名称，可为空
     * @param optionName 规格选项名称，可为空
     * @return 受控口味编码；无法确定时返回 {@code null}
     */
    public static String normalize(String groupName, String optionName) {
        String group = normalizeText(groupName);
        String option = normalizeText(optionName);
        if (group.isEmpty() || option.isEmpty()) {
            return null;
        }
        if (group.contains("辣") || group.equals("口味") && SPICE.containsKey(option)) {
            return SPICE.get(option);
        }
        if ((group.contains("糖") || group.contains("甜")) && SUGAR.containsKey(option)) {
            return SUGAR.get(option);
        }
        if ((group.contains("温") || group.contains("冰")) && TEMPERATURE.containsKey(option)) {
            return TEMPERATURE.get(option);
        }
        if (FLAVOR_GROUPS.contains(group)) {
            return FLAVOR.get(option);
        }
        return null;
    }

    /**
     * 判断标签是否属于当前受控词表。
     *
     * <p>读取模型输出或缓存值时使用；比较前只做去空白与大写归一化，不接受中文别名，
     * 保证落库、索引和缓存中始终是稳定的编码值。</p>
     *
     * @param tag 待校验标签，可为空
     * @return 属于白名单时返回 true
     */
    public static boolean isKnownTag(String tag) {
        if (tag == null) {
            return false;
        }
        String normalized = Normalizer.normalize(tag.strip(), Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        return ALL_TAGS.contains(normalized);
    }

    /**
     * 把外部传入标签归一化为受控编码；不在白名单内返回 {@code null}。
     *
     * @param tag 模型输出或缓存中的原始标签
     * @return 合法受控编码；非法值返回 {@code null}
     */
    public static String canonicalTag(String tag) {
        if (tag == null) {
            return null;
        }
        String normalized = Normalizer.normalize(tag.strip(), Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        return ALL_TAGS.contains(normalized) ? normalized : null;
    }

    /**
     * 获取完整受控词表。
     *
     * @return 不可变的有序编码集合
     */
    public static Set<String> allTags() {
        return ALL_TAGS;
    }

    /**
     * 全角/半角、大小写及空白归一化；去掉分隔标点，防止自由文本被拆成多个标签。
     *
     * @param text 原始文本
     * @return 归一化后的文本，空值返回空串
     */
    private static String normalizeText(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Punct}，。；：、（）【】]+", "");
    }
}
