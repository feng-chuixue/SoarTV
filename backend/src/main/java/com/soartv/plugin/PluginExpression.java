package com.soartv.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 声明式接口清单里的表达式求值器，对齐 BeefTV internal/protocol/expression.go。
 * 支持取值、条件、比较、数组、对象、文字、数字与转换运算符；
 * $omitEmpty 用哨兵 OMIT 表示"这个键不要出现在最终请求体里"。
 */
@Component
public class PluginExpression {

    /** 从对象或数组里删掉这个键/元素。 */
    public static final Object OMIT = new Object();

    private static final Set<String> OPERATORS = new LinkedHashSet<>(Arrays.asList(
            "$ref", "$literal", "$coalesce", "$default", "$omitEmpty", "$if", "$switch",
            "$eq", "$ne", "$gt", "$gte", "$lt", "$lte", "$in", "$and", "$or", "$not",
            "$len", "$first", "$last", "$at", "$concatArrays", "$map", "$filter", "$flatMap",
            "$sortByOrder", "$merge", "$concat", "$split", "$lower", "$upper", "$trim",
            "$add", "$multiply", "$divide", "$min", "$max", "$ceilStep",
            "$toString", "$toInt", "$toFloat", "$toBool", "$dataMime", "$dataPayload",
            "$indexObject", "$sortBy"));

    private final ObjectMapper json;

    public PluginExpression(ObjectMapper json) {
        this.json = json;
    }

    /** 递归求值：普通对象逐字段、数组逐元素、单键 $xxx 视为运算符。 */
    public Object eval(Object raw, Map<String, Object> env) {
        Object node = toJava(raw);
        if (node instanceof Map<?, ?> map) {
            if (map.size() == 1) {
                Map.Entry<?, ?> entry = map.entrySet().iterator().next();
                String key = String.valueOf(entry.getKey());
                if (key.startsWith("$")) {
                    return operate(key, entry.getValue(), env);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object value = eval(entry.getValue(), env);
                if (value != OMIT) {
                    out.put(String.valueOf(entry.getKey()), clean(value));
                }
            }
            return out;
        }
        if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) {
                Object value = eval(item, env);
                if (value != OMIT) {
                    out.add(clean(value));
                }
            }
            return out;
        }
        return node;
    }

    /** 把 JsonNode 转成普通 Map/List/标量，供 env 与响应解析使用。 */
    public Object toJavaObject(Object value) {
        return toJava(value);
    }

    /** 按点分路径从 env 里取值，支持数组下标。 */
    public Object lookup(String path, Map<String, Object> env) {
        if (path == null || path.isBlank()) {
            return null;
        }
        Object current = env;
        for (String part : path.trim().split("\\.")) {
            if (part.isEmpty()) {
                continue;
            }
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
            } else if (current instanceof List<?> list && part.matches("\\d+")) {
                int index = Integer.parseInt(part);
                current = index < list.size() ? list.get(index) : null;
            } else {
                return null;
            }
        }
        return current;
    }

    public boolean truthy(Object value) {
        if (value == null || value == OMIT) {
            return false;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.doubleValue() != 0;
        }
        if (value instanceof String s) {
            return !s.isBlank() && !"false".equalsIgnoreCase(s) && !"0".equals(s);
        }
        if (value instanceof Collection<?> c) {
            return !c.isEmpty();
        }
        if (value instanceof Map<?, ?> m) {
            return !m.isEmpty();
        }
        return true;
    }

    public boolean empty(Object value) {
        if (value == null || value == OMIT) {
            return true;
        }
        if (value instanceof String s) {
            return s.isBlank();
        }
        if (value instanceof Collection<?> c) {
            return c.isEmpty();
        }
        if (value instanceof Map<?, ?> m) {
            return m.isEmpty();
        }
        return false;
    }

    public String text(Object value) {
        if (value == null || value == OMIT) {
            return "";
        }
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    /* ---------------- 运算符 ---------------- */

    private Object operate(String op, Object arg, Map<String, Object> env) {
        if (!OPERATORS.contains(op)) {
            // 未知运算符不阻断生成，按空值处理并在试跑结果里能看到请求体少字段。
            return null;
        }
        return switch (op) {
            case "$literal" -> toJava(arg);
            case "$ref" -> {
                Object target = arg instanceof Map<?, ?> || arg instanceof JsonNode ? eval(arg, env) : arg;
                yield lookup(text(target), env);
            }
            case "$coalesce" -> {
                for (Object item : list(arg)) {
                    Object value = eval(item, env);
                    if (!empty(value)) {
                        yield value;
                    }
                }
                yield null;
            }
            case "$default" -> {
                List<Object> parts = list(arg);
                Object value = parts.isEmpty() ? null : eval(parts.get(0), env);
                yield empty(value) && parts.size() > 1 ? eval(parts.get(1), env) : value;
            }
            case "$omitEmpty" -> {
                Object value = eval(arg, env);
                yield empty(value) ? OMIT : value;
            }
            case "$if" -> {
                Map<String, Object> node = object(arg);
                yield truthy(eval(node.get("condition"), env))
                        ? eval(node.get("then"), env)
                        : eval(node.get("else"), env);
            }
            case "$switch" -> {
                Map<String, Object> node = object(arg);
                for (Object raw : list(node.get("cases"))) {
                    Map<String, Object> branch = object(raw);
                    if (truthy(eval(branch.get("when"), env))) {
                        yield eval(branch.get("then"), env);
                    }
                }
                yield node.containsKey("default") ? eval(node.get("default"), env) : null;
            }
            case "$eq" -> compare(arg, env, "eq");
            case "$ne" -> compare(arg, env, "ne");
            case "$gt" -> compare(arg, env, "gt");
            case "$gte" -> compare(arg, env, "gte");
            case "$lt" -> compare(arg, env, "lt");
            case "$lte" -> compare(arg, env, "lte");
            case "$in" -> {
                List<Object> parts = list(arg);
                Object needle = parts.isEmpty() ? null : eval(parts.get(0), env);
                Object haystack = parts.size() > 1 ? eval(parts.get(1), env) : null;
                if (haystack instanceof Collection<?> items) {
                    for (Object item : items) {
                        if (looseEquals(needle, item)) {
                            yield true;
                        }
                    }
                } else if (haystack instanceof String s) {
                    yield s.contains(text(needle));
                }
                yield false;
            }
            case "$and" -> {
                for (Object item : list(arg)) {
                    if (!truthy(eval(item, env))) {
                        yield false;
                    }
                }
                yield true;
            }
            case "$or" -> {
                for (Object item : list(arg)) {
                    if (truthy(eval(item, env))) {
                        yield true;
                    }
                }
                yield false;
            }
            case "$not" -> !truthy(eval(arg, env));
            case "$len" -> sizeOf(eval(arg, env));
            case "$first" -> {
                Object value = eval(arg, env);
                yield value instanceof List<?> l && !l.isEmpty() ? l.get(0) : null;
            }
            case "$last" -> {
                Object value = eval(arg, env);
                yield value instanceof List<?> l && !l.isEmpty() ? l.get(l.size() - 1) : null;
            }
            case "$at" -> {
                List<Object> parts = list(arg);
                Object value = parts.isEmpty() ? null : eval(parts.get(0), env);
                int index = parts.size() > 1 ? number(eval(parts.get(1), env)).intValue() : 0;
                yield value instanceof List<?> l && index >= 0 && index < l.size() ? l.get(index) : null;
            }
            case "$concatArrays" -> {
                List<Object> out = new ArrayList<>();
                for (Object item : list(arg)) {
                    Object value = eval(item, env);
                    if (value instanceof Collection<?> c) {
                        out.addAll(c);
                    } else if (!empty(value)) {
                        out.add(value);
                    }
                }
                yield out;
            }
            case "$map" -> iterate(arg, env, false, false);
            case "$flatMap" -> iterate(arg, env, false, true);
            case "$filter" -> iterate(arg, env, true, false);
            case "$sortByOrder" -> {
                Object value = eval(arg, env);
                if (!(value instanceof List<?> items)) {
                    yield value;
                }
                List<Object> sorted = new ArrayList<>(items);
                sorted.sort(Comparator.comparingDouble(item -> orderOf(item)));
                yield sorted;
            }
            case "$sortBy" -> {
                Map<String, Object> node = object(arg);
                Object value = eval(node.get("from"), env);
                String key = text(node.get("key"));
                if (!(value instanceof List<?> items)) {
                    yield value;
                }
                List<Object> sorted = new ArrayList<>(items);
                sorted.sort(Comparator.comparing(item -> text(field(item, key)), String.CASE_INSENSITIVE_ORDER));
                yield sorted;
            }
            case "$merge" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                for (Object item : list(arg)) {
                    Object value = eval(item, env);
                    if (value instanceof Map<?, ?> map) {
                        for (Map.Entry<?, ?> entry : map.entrySet()) {
                            if (entry.getValue() != OMIT) {
                                out.put(String.valueOf(entry.getKey()), clean(entry.getValue()));
                            }
                        }
                    }
                }
                yield out;
            }
            case "$concat" -> {
                StringBuilder builder = new StringBuilder();
                for (Object item : list(arg)) {
                    Object value = eval(item, env);
                    if (value != null && value != OMIT) {
                        builder.append(text(value));
                    }
                }
                yield builder.toString();
            }
            case "$split" -> {
                List<Object> parts = list(arg);
                String value = text(parts.isEmpty() ? null : eval(parts.get(0), env));
                String separator = parts.size() > 1 ? text(eval(parts.get(1), env)) : "";
                yield new ArrayList<>(Arrays.asList(value.split(Pattern.quote(separator), -1)));
            }
            case "$lower" -> text(eval(arg, env)).toLowerCase(Locale.ROOT);
            case "$upper" -> text(eval(arg, env)).toUpperCase(Locale.ROOT);
            case "$trim" -> text(eval(arg, env)).trim();
            case "$add" -> arithmetic(arg, env, "add");
            case "$multiply" -> arithmetic(arg, env, "multiply");
            case "$divide" -> arithmetic(arg, env, "divide");
            case "$min" -> arithmetic(arg, env, "min");
            case "$max" -> arithmetic(arg, env, "max");
            case "$ceilStep" -> {
                List<Object> parts = list(arg);
                double value = parts.isEmpty() ? 0 : number(eval(parts.get(0), env)).doubleValue();
                double step = parts.size() > 1 ? number(eval(parts.get(1), env)).doubleValue() : 1;
                yield step == 0 ? value : Math.ceil(value / step) * step;
            }
            case "$toString" -> text(eval(arg, env));
            case "$toInt" -> number(eval(arg, env)).intValue();
            case "$toFloat" -> number(eval(arg, env)).doubleValue();
            case "$toBool" -> truthy(eval(arg, env));
            case "$dataMime" -> dataMime(eval(arg, env));
            case "$dataPayload" -> dataPayload(eval(arg, env));
            case "$indexObject" -> {
                Map<String, Object> node = object(arg);
                Object from = eval(node.get("from"), env);
                String key = text(node.get("key"));
                Map<String, Object> out = new LinkedHashMap<>();
                if (from instanceof Collection<?> items) {
                    for (Object item : items) {
                        out.put(text(field(item, key.isEmpty() ? "id" : key)), item);
                    }
                }
                yield out;
            }
            default -> null;
        };
    }

    private Object iterate(Object arg, Map<String, Object> env, boolean filter, boolean flatten) {
        Map<String, Object> node = object(arg);
        Object from = eval(node.get("from"), env);
        String alias = node.get("as") == null ? "item" : text(node.get("as"));
        if (!(from instanceof Collection<?> items)) {
            return new ArrayList<>();
        }
        List<Object> out = new ArrayList<>();
        for (Object item : items) {
            Map<String, Object> child = new LinkedHashMap<>(env);
            child.put(alias, item);
            if (filter) {
                if (truthy(eval(node.get("where"), child))) {
                    out.add(item);
                }
            } else {
                Object value = eval(node.get("in"), child);
                if (value != OMIT) {
                    if (flatten && value instanceof Collection<?> c) {
                        out.addAll(c);
                    } else if (!empty(value)) {
                        out.add(value);
                    }
                }
            }
        }
        return out;
    }

    private Object compare(Object arg, Map<String, Object> env, String mode) {
        List<Object> parts = list(arg);
        Object left = parts.isEmpty() ? null : eval(parts.get(0), env);
        Object right = parts.size() > 1 ? eval(parts.get(1), env) : null;
        return switch (mode) {
            case "eq" -> looseEquals(left, right);
            case "ne" -> !looseEquals(left, right);
            case "gt" -> compareNumbers(left, right) > 0;
            case "gte" -> compareNumbers(left, right) >= 0;
            case "lt" -> compareNumbers(left, right) < 0;
            case "lte" -> compareNumbers(left, right) <= 0;
            default -> false;
        };
    }

    private Object arithmetic(Object arg, Map<String, Object> env, String mode) {
        List<Object> parts = list(arg);
        List<Double> values = new ArrayList<>();
        for (Object item : parts) {
            Object value = eval(item, env);
            if (value != null && value != OMIT) {
                values.add(number(value).doubleValue());
            }
        }
        if (values.isEmpty()) {
            return 0;
        }
        double result = switch (mode) {
            case "multiply" -> values.stream().reduce(1d, (a, b) -> a * b);
            case "divide" -> {
                double r = values.get(0);
                for (int i = 1; i < values.size(); i++) {
                    r = values.get(i) == 0 ? 0 : r / values.get(i);
                }
                yield r;
            }
            case "min" -> values.stream().min(Double::compareTo).orElse(0d);
            case "max" -> values.stream().max(Double::compareTo).orElse(0d);
            default -> values.stream().reduce(0d, Double::sum);
        };
        if (result == Math.rint(result) && !Double.isInfinite(result)) {
            return (long) result;
        }
        return result;
    }

    private boolean looseEquals(Object left, Object right) {
        if (left == null || left == OMIT || right == null || right == OMIT) {
            return left == right || (isNullLike(left) && isNullLike(right));
        }
        if (left instanceof Number && right instanceof Number) {
            return number(left).compareTo(number(right)) == 0;
        }
        if (left instanceof Boolean || right instanceof Boolean) {
            return truthy(left) == truthy(right);
        }
        return Objects.equals(text(left), text(right));
    }

    private boolean isNullLike(Object value) {
        return value == null || value == OMIT || (value instanceof String s && s.isBlank());
    }

    private int compareNumbers(Object left, Object right) {
        if (left instanceof Number || right instanceof Number) {
            return number(left).compareTo(number(right));
        }
        return text(left).compareTo(text(right));
    }

    private BigDecimal number(Object value) {
        if (value instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        try {
            return new BigDecimal(text(value).trim());
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private int sizeOf(Object value) {
        if (value == null || value == OMIT) {
            return 0;
        }
        if (value instanceof Collection<?> c) {
            return c.size();
        }
        if (value instanceof Map<?, ?> m) {
            return m.size();
        }
        return text(value).length();
    }

    private double orderOf(Object item) {
        Object value = field(item, "order");
        return value == null ? Double.MAX_VALUE : number(value).doubleValue();
    }

    private Object field(Object item, String key) {
        if (item instanceof Map<?, ?> map) {
            return map.get(key);
        }
        return null;
    }

    private String dataMime(Object value) {
        if (value instanceof Map<?, ?> map) {
            Object mime = map.get("mimeType");
            if (mime != null) {
                return text(mime);
            }
        }
        String text = text(value);
        if (text.startsWith("data:")) {
            int semi = text.indexOf(';');
            return semi > 5 ? text.substring(5, semi) : "";
        }
        return "";
    }

    private String dataPayload(Object value) {
        String text = text(value);
        int comma = text.indexOf(',');
        return text.startsWith("data:") && comma >= 0 ? text.substring(comma + 1) : text;
    }

    /* ---------------- 结构转换 ---------------- */

    public Object clean(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() != OMIT) {
                    out.put(String.valueOf(entry.getKey()), clean(entry.getValue()));
                }
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) {
                if (item != OMIT) {
                    out.add(clean(item));
                }
            }
            return out;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> object(Object value) {
        Object java = toJava(value);
        return java instanceof Map<?, ?> ? (Map<String, Object>) java : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(Object value) {
        Object java = toJava(value);
        if (java instanceof List<?>) {
            return new ArrayList<>((List<Object>) java);
        }
        if (java == null || java == OMIT) {
            return new ArrayList<>();
        }
        List<Object> out = new ArrayList<>();
        out.add(java);
        return out;
    }

    /** JsonNode 与 Java 结构混用时统一成 Map/List/标量，避免运算符拿到 NullNode。 */
    private Object toJava(Object value) {
        if (value == null || value == OMIT) {
            return value;
        }
        if (value instanceof JsonNode node) {
            if (node.isMissingNode() || node.isNull()) {
                return null;
            }
            return json.convertValue(node, Object.class);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.put(String.valueOf(entry.getKey()), toJava(entry.getValue()));
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) {
                out.add(toJava(item));
            }
            return out;
        }
        return value;
    }
}
