package com.kdyzm.trojan.client.netty.geo;

import com.kdyzm.trojan.client.netty.geo.cron.CronExpression;

import java.text.ParseException;
import java.util.Date;

/**
 * Geo 定时更新计划：启用开关 + Quartz 风格 cron 表达式（6~7 字段，支持 ? L W #）。
 * 构造时不仅解析语法，还要求存在未来触发时间，避免保存“语法合法但永不运行”的表达式；
 * 校验失败抛 IllegalArgumentException，由 API 转成 400。
 */
public final class GeoUpdateSchedule {

    /** 默认每天 03:00 更新 */
    public static final String DEFAULT_CRON = "0 0 3 * * ?";

    private final boolean enabled;
    private final String cron;

    public GeoUpdateSchedule(boolean enabled, String cron) {
        String normalized = normalize(cron);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Cron 表达式不能为空");
        }
        String[] fields = normalized.split(" ");
        if (fields.length != 6 && fields.length != 7) {
            throw new IllegalArgumentException(
                    "Cron 表达式必须包含 6 或 7 个字段（秒 分 时 日 月 周 [年]）");
        }
        CronExpression expression = parse(normalized);
        //只有启用时才要求存在未来触发时间；已过期的计划必须允许用户关闭或保留禁用状态
        if (enabled && nextValidTime(expression) == null) {
            throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
        }
        this.enabled = enabled;
        this.cron = normalized;
    }

    /**
     * geo-settings.yml 里还没有 schedule 配置时的默认值：
     * 沿用旧配置 geo.update.intervalHours（0 关闭），生成近似等价的 cron 并给出近似说明。
     */
    public static GeoUpdateSchedule fromIntervalHours(int hours) {
        if (hours <= 0) {
            return new GeoUpdateSchedule(false, DEFAULT_CRON);
        }
        if (hours < 24) {
            //不足一天：按小时步长，cron 的步长在每个自然日归零，与“每隔 N 小时”只是近似
            return new GeoUpdateSchedule(true, "0 0 0/" + hours + " * * ?");
        }
        int days = hours / 24;
        if (days <= 1) {
            return new GeoUpdateSchedule(true, DEFAULT_CRON);
        }
        if (days > 31) {
            //日字段步长上限 31，更大的间隔退化为每月 1 日
            return new GeoUpdateSchedule(true, "0 0 3 1 * ?");
        }
        //按天步长：Quartz 的日字段步长在每个月归零，跨月时最后一段间隔会短一些
        return new GeoUpdateSchedule(true, "0 0 3 1/" + days + " * ?");
    }

    public static String normalize(String cron) {
        if (cron == null) {
            return "";
        }
        return cron.trim().replaceAll("\\s+", " ");
    }

    public static CronExpression parse(String cron) {
        String normalized = normalize(cron);
        try {
            return new CronExpression(normalized);
        } catch (ParseException e) {
            throw new IllegalArgumentException("Cron 表达式无效: " + e.getMessage(), e);
        }
    }

    /**
     * 下一个触发时刻；没有未来触发点时抛 IllegalArgumentException。
     * Quartz 对部分可分但无解的表达式（如 2 月 31 日）返回 null，对另一些（如 * L）抛运行时异常，
     * 这里统一成一个可被 API 处理成 400 的异常。
     */
    public static Date nextAfter(CronExpression expression, Date from) {
        Date next;
        try {
            next = expression.getNextValidTimeAfter(from);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
        }
        if (next == null) {
            throw new IllegalArgumentException("Cron 表达式没有有效的运行时间");
        }
        return next;
    }

    public static Date nextValidTime(CronExpression expression) {
        try {
            return expression.getNextValidTimeAfter(new Date());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 下一个触发时刻；构造时已保证存在未来触发点 */
    public Date nextAfter(Date from) {
        return nextAfter(parse(cron), from);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getCron() {
        return cron;
    }
}
