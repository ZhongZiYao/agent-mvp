import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * ★ 站 26：把一个 SQL 迁移文件应用到本机 PG —— <b>没有 psql 时的替代方案</b>。
 *
 * <p>★ <b>站 63 之后本脚本是【应急工具】，不是常规路径</b>：
 * 迁移已由 Flyway 接管（应用启动时自动应用 {@code src/main/resources/db/migration/} 里的文件）
 * ⇒ 常规改表只要<b>加一个迁移文件</b>，不需要手工执行任何 SQL。</p>
 *
 * <p>用法（单文件源码模式，不需要编译）：</p>
 * <pre>
 * java -cp "$(cat target/cp-run.txt)" scripts/ApplySql.java \
 *      src/main/resources/db/migration/V20__application_consistency.sql
 * </pre>
 *
 * <p>⚠️ <b>为什么这个文件在 {@code scripts/} 而不是 {@code target/}</b>：
 * {@code target/} 是 gitignore 的目录，{@code mvn clean} 会把它整个删掉
 * ⇒ 文档里引用 target 下的脚本，别人照着做就会「文件不存在」。</p>
 *
 * <p>⚠️ 按分号切语句：这些迁移里没有字符串内含 {@code ';'} 的情况，
 * 且整行 {@code --} 注释会先被剥掉。
 * <b>★ 但 {@code DO $$ ... $$} 块里有分号</b> ⇒ 切之前先把整块挖出来占位，
 * 切完再放回去（否则 PL/pgSQL 块会被切碎 ⇒ 语法错误）。
 * 【实测】这是站 28 跑真机时踩到的：V6 的幂等补丁是 DO 块，被切碎后直接语法错误。</p>
 */
public class ApplySql {

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("用法：java -cp <classpath> scripts/ApplySql.java <sql文件> [更多文件...]");
            System.exit(2);
        }
        String url = System.getenv().getOrDefault("MVP_DB_URL",
                "jdbc:postgresql://127.0.0.1:5432/customer_service");
        String user = System.getenv().getOrDefault("MVP_DB_USERNAME", "postgres");
        String password = System.getenv().getOrDefault("MVP_DB_PASSWORD", "123456");
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            for (String file : args) {
                String sql = Files.readString(Path.of(file), StandardCharsets.UTF_8);
                int applied = 0;
                // ★ 站 30：先剥注释再切块 —— 否则注释里出现的 "$$"（比如「走 DO $$ 判定」）
                //   会被当成块的开头，把后面的语句截断（实测报 "Expected terminating $$"）。
                for (String stmt : splitStatements(stripComments(sql))) {
                    String one = stmt.trim();
                    if (one.isEmpty()) {
                        continue;
                    }
                    try (Statement st = c.createStatement()) {
                        st.execute(one);
                        applied++;
                    }
                }
                System.out.println(file + " => 执行 " + applied + " 条语句");
            }
            printCount(c, "cs_knowledge");
            // ★ 向量表也看一眼：上传/删除文档后它必须跟着变（不然召回的是「已下架」的内容）
            printCount(c, "cs_knowledge_vector");
        }
    }

    /** 打印一张表的行数（表不存在时跳过）。 */
    private static void printCount(Connection c, String table) {
        try (Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery("select count(*) from " + table)) {
            rs.next();
            System.out.println(table + " 当前条数 = " + rs.getInt(1));
        } catch (Exception e) {
            System.out.println(table + " 统计跳过：" + e.getMessage());
        }
    }

    /**
     * 按分号切语句，但<b>保护 {@code $$ ... $$} 块</b>（PL/pgSQL 的 DO 块里有分号）。
     */
    private static java.util.List<String> splitStatements(String sql) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        java.util.List<String> blocks = new java.util.ArrayList<>();
        StringBuilder current = new StringBuilder();
        int i = 0;
        while (i < sql.length()) {
            if (sql.startsWith("$$", i)) {
                int end = sql.indexOf("$$", i + 2);
                if (end < 0) {
                    current.append(sql, i, sql.length());
                    break;
                }
                blocks.add(sql.substring(i, end + 2));
                current.append("\u0000BLOCK").append(blocks.size() - 1).append("\u0000");
                i = end + 2;
                continue;
            }
            char c = sql.charAt(i);
            if (c == ';') {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
            i++;
        }
        parts.add(current.toString());
        java.util.List<String> result = new java.util.ArrayList<>();
        for (String part : parts) {
            String restored = part;
            for (int index = 0; index < blocks.size(); index++) {
                restored = restored.replace("\u0000BLOCK" + index + "\u0000", blocks.get(index));
            }
            result.add(restored);
        }
        return result;
    }

    /** 去掉整行注释（SQL 里没有字符串内的 ';'，所以按行剥注释是安全的）。 */
    private static String stripComments(String sql) {
        StringBuilder sb = new StringBuilder();
        for (String line : sql.split("\n")) {
            if (line.trim().startsWith("--")) {
                continue;
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }
}
