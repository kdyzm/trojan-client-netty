package com.kdyzm.trojan.client.netty;

import com.kdyzm.trojan.client.netty.bootstrap.DataDirectory;
import com.kdyzm.trojan.client.netty.config.Config;
import com.kdyzm.trojan.client.netty.geo.HttpGeoDownloader;
import com.kdyzm.trojan.client.netty.server.NettyServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * @author kdyzm
 * @date 2021-04-23
 */
public class Main {

    public static void main(String[] args) {
        //必须在任何 HttpURLConnection 初始化前放开隧道 Basic 认证，否则带认证的 HTTPS 代理下载会 407
        HttpGeoDownloader.enableTunnelingBasicAuth();
        //先定位数据目录并写入系统属性：logback/config.yml 都依赖它，必须在任何 logger 之前执行
        DataDirectory.bootstrap();
        Logger log = LoggerFactory.getLogger(Main.class);
        log.info("proxy netty server is starting ......");
        String configFile = System.getProperty(DataDirectory.DATA_DIR_PROPERTY) + "/config.yml";
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(Config.class);
            //注册 shutdown hook：Ctrl+C / kill 时优雅关闭（关闭 accept channel 并停掉各 EventLoopGroup）
            ctx.registerShutdownHook();
            ctx.refresh();

            NettyServer server = ctx.getBean(NettyServer.class);
            server.start();
        } catch (Exception e) {
            log.error("代理服务器启动失败，请检查端口是否被占用、{} 语法与字段是否正确", configFile, e);
            System.exit(1);
        }
    }
}
