package com.kdyzm.trojan.client.netty.properties;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 用户热更新测试：文件修改后再次读取可见新内容；文件删除后保留旧数据
 */
public class ConfigUtilTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private void write(File file, String content) throws Exception {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            writer.write(content);
        }
    }

    private ConfigProperties properties(String usersPath) {
        ConfigProperties props = new ConfigProperties();
        props.setAuthenticationPath(usersPath);
        return props;
    }

    @Test
    public void testUsersReloadAfterFileChange() throws Exception {
        File users = tempFolder.newFile("users.properties");
        write(users, "alice=secret123\n");
        ConfigProperties props = properties(users.getAbsolutePath());
        ConfigUtil configUtil = new ConfigUtil(props,
                new DataPaths(props, tempFolder.getRoot().getAbsolutePath()));

        Map<String, String> first = configUtil.getUsers();
        assertEquals("secret123", first.get("alice"));

        Thread.sleep(1100);
        write(users, "alice=newpass\nbob=pass2\n");
        Map<String, String> second = configUtil.getUsers();
        //文件变更后再次读取应可见新用户表
        assertEquals("newpass", second.get("alice"));
        assertEquals("pass2", second.get("bob"));
        assertTrue("重载后返回新 map 实例", first != second);
    }

    @Test
    public void testUsersMalformedEscapeKeepsOldData() throws Exception {
        File users = tempFolder.newFile("users.properties");
        write(users, "alice=secret123\n");
        ConfigProperties props = properties(users.getAbsolutePath());
        ConfigUtil configUtil = new ConfigUtil(props,
                new DataPaths(props, tempFolder.getRoot().getAbsolutePath()));
        Map<String, String> first = configUtil.getUsers();
        assertEquals("secret123", first.get("alice"));

        Thread.sleep(1100);
        //截断的 unicode 转义(内容为 bob=反斜杠u12)：修复前 IllegalArgumentException 逃逸 catch
        //注:源码中不可出现裸反斜杠+u(编译器 Unicode 预处理),此处用字符拼接生成反斜杠
        write(users, "alice=secret123\nbob=" + '\\' + "u12\n");
        Map<String, String> second = configUtil.getUsers();
        assertFalse("畸形内容应保留旧数据，而非抛异常", second.isEmpty());
        assertEquals("secret123", second.get("alice"));
    }
}
