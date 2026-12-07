package hpcc.web; // Web 后端所在包

import java.util.ArrayList; // 动态列表
import java.util.LinkedHashMap; // 有序映射
import java.util.List; // 列表接口
import java.util.Map; // 映射接口

/**
 * Minimal JSON serializer / parser used by the REST layer (zero external dependencies).
 * REST 接口使用的极简 JSON 序列化与解析工具（零外部依赖）。
 * 序列化支持 Map / List / 数组 / String / Number / Boolean / null；
 * 解析采用递归下降，返回 LinkedHashMap / ArrayList / String / Double / Long / Boolean / null。
 */
public final class Json { // JSON 工具类
    private Json() {} // 禁止实例化

    /* ==================== 序列化 ==================== */

    /** Serialize a Java object graph to a JSON string. 将 Java 对象图序列化为 JSON 字符串。 */
    public static String write(Object o) { // 输入任意受支持对象
        StringBuilder sb = new StringBuilder(256); // 输出缓冲
        writeValue(sb, o); // 递归写出
        return sb.toString(); // 返回 JSON 文本
    } // 结束 write

    @SuppressWarnings("unchecked") // Map/List 泛型在运行时不检查
    static void writeValue(StringBuilder sb, Object o) { // 递归写出一个值
        if (o == null) { sb.append("null"); return; } // 空值
        if (o instanceof String) { writeString(sb, (String) o); return; } // 字符串
        if (o instanceof Number) { writeNumber(sb, (Number) o); return; } // 数字
        if (o instanceof Boolean) { sb.append(((Boolean) o) ? "true" : "false"); return; } // 布尔
        if (o instanceof Map) { // 映射 → JSON 对象
            sb.append('{'); // 开括号
            boolean first = true; // 首元素标记
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) { // 遍历键值对
                if (!first) sb.append(','); // 分隔符
                first = false; // 后续元素
                writeString(sb, String.valueOf(e.getKey())); // 键
                sb.append(':'); // 冒号
                writeValue(sb, e.getValue()); // 值
            } // 结束遍历
            sb.append('}'); // 闭括号
            return; // 完成
        } // 结束映射
        if (o instanceof List) { writeArray(sb, ((List<?>) o).toArray()); return; } // 列表 → 数组
        if (o instanceof Object[]) { writeArray(sb, (Object[]) o); return; } // 对象数组
        if (o instanceof int[]) { // int 数组
            int[] a = (int[]) o; Object[] box = new Object[a.length]; // 装箱
            for (int i = 0; i < a.length; i++) box[i] = a[i]; // 逐个装箱
            writeArray(sb, box); return; // 写出
        } // 结束 int[]
        if (o instanceof long[]) { // long 数组
            long[] a = (long[]) o; Object[] box = new Object[a.length]; // 装箱
            for (int i = 0; i < a.length; i++) box[i] = a[i]; // 逐个装箱
            writeArray(sb, box); return; // 写出
        } // 结束 long[]
        if (o instanceof double[]) { // double 数组
            double[] a = (double[]) o; Object[] box = new Object[a.length]; // 装箱
            for (int i = 0; i < a.length; i++) box[i] = a[i]; // 逐个装箱
            writeArray(sb, box); return; // 写出
        } // 结束 double[]
        if (o instanceof boolean[]) { // boolean 数组
            boolean[] a = (boolean[]) o; Object[] box = new Object[a.length]; // 装箱
            for (int i = 0; i < a.length; i++) box[i] = a[i]; // 逐个装箱
            writeArray(sb, box); return; // 写出
        } // 结束 boolean[]
        writeString(sb, o.toString()); // 其他类型退化为字符串
    } // 结束 writeValue

    static void writeArray(StringBuilder sb, Object[] a) { // 写出 JSON 数组
        sb.append('['); // 开括号
        for (int i = 0; i < a.length; i++) { // 遍历元素
            if (i > 0) sb.append(','); // 分隔符
            writeValue(sb, a[i]); // 递归
        } // 结束遍历
        sb.append(']'); // 闭括号
    } // 结束 writeArray

    static void writeNumber(StringBuilder sb, Number n) { // 写出 JSON 数字
        if (n instanceof Double || n instanceof Float) { // 浮点数
            double d = n.doubleValue(); // 取 double
            if (Double.isNaN(d) || Double.isInfinite(d)) { sb.append("null"); return; } // 非法值 → null（JSON 无 NaN）
            if (d == Math.floor(d) && Math.abs(d) < 1e15) { sb.append(Long.toString((long) d)); return; } // 整数值不带小数点
            sb.append(Double.toString(d)); // 常规小数（JS 可解析科学计数法）
            return; // 完成
        } // 结束浮点
        sb.append(n.toString()); // 整数与 BigInteger 直接输出
    } // 结束 writeNumber

    static void writeString(StringBuilder sb, String s) { // 写出 JSON 字符串（带转义）
        sb.append('"'); // 开引号
        for (int i = 0; i < s.length(); i++) { // 遍历字符
            char c = s.charAt(i); // 当前字符
            switch (c) { // 按字符转义
                case '"': sb.append("\\\""); break; // 双引号
                case '\\': sb.append("\\\\"); break; // 反斜杠
                case '\n': sb.append("\\n"); break; // 换行
                case '\r': sb.append("\\r"); break; // 回车
                case '\t': sb.append("\\t"); break; // 制表符
                default: // 其他字符
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); // 控制字符 →  unicode 转义序列
                    else sb.append(c); // 常规字符直接输出（UTF-8）
            } // 结束 switch
        } // 结束遍历
        sb.append('"'); // 闭引号
    } // 结束 writeString

    /* ==================== 解析 ==================== */

    /** Parse a JSON text into Map/List/String/Long/Double/Boolean/null. 将 JSON 文本解析为 Java 对象。 */
    public static Object parse(String text) { // 输入 JSON 文本
        int[] pos = {0}; // 游标（数组以便在递归中传递）
        skipWs(text, pos); // 跳过前导空白
        Object v = parseValue(text, pos); // 解析值
        return v; // 返回
    } // 结束 parse

    static Object parseValue(String s, int[] p) { // 解析任意值
        skipWs(s, p); // 跳过空白
        if (p[0] >= s.length()) throw new IllegalArgumentException("unexpected end of JSON"); // 空输入
        char c = s.charAt(p[0]); // 首字符
        if (c == '{') return parseObject(s, p); // 对象
        if (c == '[') return parseArray(s, p); // 数组
        if (c == '"') return parseString(s, p); // 字符串
        if (c == 't') { expect(s, p, "true"); return Boolean.TRUE; } // 字面量 true
        if (c == 'f') { expect(s, p, "false"); return Boolean.FALSE; } // 字面量 false
        if (c == 'n') { expect(s, p, "null"); return null; } // 字面量 null
        return parseNumber(s, p); // 数字
    } // 结束 parseValue

    static Map<String, Object> parseObject(String s, int[] p) { // 解析对象
        Map<String, Object> map = new LinkedHashMap<>(); // 保序映射
        p[0]++; // 跳过 '{'
        skipWs(s, p); // 空白
        if (p[0] < s.length() && s.charAt(p[0]) == '}') { p[0]++; return map; } // 空对象
        while (true) { // 逐个键值对
            skipWs(s, p); // 空白
            String key = parseString(s, p); // 键
            skipWs(s, p); // 空白
            if (p[0] >= s.length() || s.charAt(p[0]) != ':') throw new IllegalArgumentException("expected ':' at " + p[0]); // 冒号
            p[0]++; // 跳过 ':'
            Object val = parseValue(s, p); // 值
            map.put(key, val); // 存入
            skipWs(s, p); // 空白
            if (p[0] < s.length() && s.charAt(p[0]) == ',') { p[0]++; continue; } // 逗号 → 下一对
            if (p[0] < s.length() && s.charAt(p[0]) == '}') { p[0]++; return map; } // 结束
            throw new IllegalArgumentException("expected ',' or '}' at " + p[0]); // 语法错误
        } // 结束循环
    } // 结束 parseObject

    static List<Object> parseArray(String s, int[] p) { // 解析数组
        List<Object> list = new ArrayList<>(); // 输出列表
        p[0]++; // 跳过 '['
        skipWs(s, p); // 空白
        if (p[0] < s.length() && s.charAt(p[0]) == ']') { p[0]++; return list; } // 空数组
        while (true) { // 逐个元素
            list.add(parseValue(s, p)); // 解析并加入
            skipWs(s, p); // 空白
            if (p[0] < s.length() && s.charAt(p[0]) == ',') { p[0]++; continue; } // 逗号 → 下一个
            if (p[0] < s.length() && s.charAt(p[0]) == ']') { p[0]++; return list; } // 结束
            throw new IllegalArgumentException("expected ',' or ']' at " + p[0]); // 语法错误
        } // 结束循环
    } // 结束 parseArray

    static String parseString(String s, int[] p) { // 解析字符串
        if (s.charAt(p[0]) != '"') throw new IllegalArgumentException("expected '\"' at " + p[0]); // 必须引号开头
        p[0]++; // 跳过开引号
        StringBuilder sb = new StringBuilder(); // 输出
        while (p[0] < s.length()) { // 扫描
            char c = s.charAt(p[0]++); // 当前字符
            if (c == '"') return sb.toString(); // 闭引号 → 完成
            if (c == '\\') { // 转义序列
                char e = s.charAt(p[0]++); // 转义字符
                switch (e) { // 按类型还原
                    case '"': sb.append('"'); break; // 双引号
                    case '\\': sb.append('\\'); break; // 反斜杠
                    case '/': sb.append('/'); break; // 斜杠
                    case 'n': sb.append('\n'); break; // 换行
                    case 'r': sb.append('\r'); break; // 回车
                    case 't': sb.append('\t'); break; // 制表符
                    case 'b': sb.append('\b'); break; // 退格
                    case 'f': sb.append('\f'); break; // 换页
                    case 'u': // unicode 转义（反斜杠 u + 4 位十六进制）
                        sb.append((char) Integer.parseInt(s.substring(p[0], p[0] + 4), 16)); // 十六进制 → 字符
                        p[0] += 4; // 跳过 4 位
                        break; // 完成
                    default: throw new IllegalArgumentException("bad escape \\" + e); // 非法转义
                } // 结束 switch
            } else sb.append(c); // 常规字符
        } // 结束扫描
        throw new IllegalArgumentException("unterminated string"); // 未闭合
    } // 结束 parseString

    static Number parseNumber(String s, int[] p) { // 解析数字
        int st = p[0]; // 起点
        while (p[0] < s.length() && "+-.eE0123456789".indexOf(s.charAt(p[0])) >= 0) p[0]++; // 扫描数字字符
        String tok = s.substring(st, p[0]); // 数字文本
        if (tok.contains(".") || tok.contains("e") || tok.contains("E")) return Double.parseDouble(tok); // 浮点
        try { return Long.parseLong(tok); } catch (NumberFormatException e) { return Double.parseDouble(tok); } // 整数（超范围退化为浮点）
    } // 结束 parseNumber

    static void expect(String s, int[] p, String lit) { // 校验字面量
        if (!s.startsWith(lit, p[0])) throw new IllegalArgumentException("expected '" + lit + "' at " + p[0]); // 不匹配则报错
        p[0] += lit.length(); // 跳过
    } // 结束 expect

    static void skipWs(String s, int[] p) { // 跳过空白字符
        while (p[0] < s.length() && Character.isWhitespace(s.charAt(p[0]))) p[0]++; // 逐个跳过
    } // 结束 skipWs

    /* ==================== 便捷方法 ==================== */

    /** New ordered empty object map. 新建有序空对象。 */
    public static Map<String, Object> obj() { return new LinkedHashMap<>(); } // 返回 LinkedHashMap

    /** New object map with one entry. 新建含单个键值的对象。 */
    public static Map<String, Object> obj(String k, Object v) { Map<String, Object> m = obj(); m.put(k, v); return m; } // 构造并返回

    /** New object map from alternating key/value pairs: obj(k1,v1,k2,v2,...). 由键值对序列构造对象。 */
    public static Map<String, Object> obj(Object... kv) { // 输入交替的键与值
        if (kv.length % 2 != 0) throw new IllegalArgumentException("Json.obj 需要偶数个参数（键值成对）"); // 参数校验
        Map<String, Object> m = obj(); // 新建映射
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]); // 逐对写入
        return m; // 返回
    } // 结束 obj

    /** New list. 新建列表。 */
    public static List<Object> arr(Object... items) { List<Object> l = new ArrayList<>(); for (Object o : items) l.add(o); return l; } // 构造并返回

    /** Read an int field with default. 读取整数字段（带默认值）。 */
    public static int getInt(Map<String, Object> m, String key, int def) { // 输入映射与键
        Object v = (m == null) ? null : m.get(key); // 取值
        if (v instanceof Number) return ((Number) v).intValue(); // 数字 → int
        if (v instanceof String) try { return Integer.parseInt(((String) v).trim()); } catch (NumberFormatException ignored) { } // 字符串尝试解析
        return def; // 缺省
    } // 结束 getInt

    /** Read a string field with default. 读取字符串字段（带默认值）。 */
    public static String getStr(Map<String, Object> m, String key, String def) { // 输入映射与键
        Object v = (m == null) ? null : m.get(key); // 取值
        return (v == null) ? def : String.valueOf(v); // 空则缺省
    } // 结束 getStr

    /** Read a boolean field with default. 读取布尔字段（带默认值）。 */
    public static boolean getBool(Map<String, Object> m, String key, boolean def) { // 输入映射与键
        Object v = (m == null) ? null : m.get(key); // 取值
        if (v instanceof Boolean) return (Boolean) v; // 布尔直接返回
        if (v instanceof String) return Boolean.parseBoolean(((String) v).trim()); // 字符串解析
        return def; // 缺省
    } // 结束 getBool

    /** Short hex digest string of bytes (for displaying group elements). 字节的短十六进制摘要（用于展示群元素）。 */
    public static String hex(byte[] b, int max) { // 输入字节与最大长度
        StringBuilder sb = new StringBuilder(); // 输出
        for (int i = 0; i < Math.min(b.length, max); i++) sb.append(String.format("%02x", b[i] & 0xff)); // 逐字节转十六进制
        if (b.length > max) sb.append("…"); // 截断标记
        return sb.toString(); // 返回
    } // 结束 hex
} // 结束 Json
