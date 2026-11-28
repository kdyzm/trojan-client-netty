package com.kdyzm.trojan.client.netty.geo;

import java.io.IOException;
import java.util.List;

public interface GeoAdmin {

    GeoStatus status();

    boolean updateNow();

    GeoDownloadSettings downloadSettings();

    void saveDownloadSettings(String mode, String proxyUrl, String username,
                              String password, boolean clearPassword) throws IOException;

    List<GeoUpdateRecord> updateHistory(int limit);

    /**
     * 本机 HTTP 代理地址，供页面展示“本地 HTTP 代理”模式实际使用的地址；无法确定时返回 null。
     */
    default String localProxyUrl() {
        return null;
    }

    GeoUpdateSchedule updateSchedule();

    /** 保存定时计划并立即重排；cron 非法时抛 IllegalArgumentException */
    void saveUpdateSchedule(boolean enabled, String cron) throws IOException;

    /** 当前已排期的下次触发时间；未启用时为 0 */
    long nextRunMillis();

    /** 上次成功下载时间（优先取持久化的下载时间）；未知时为 0 */
    long lastSuccessMillis();

    /** 按任意 cron 计算未来触发时间，用于弹框预览 */
    List<Long> previewRuns(String cron, int count);
}
