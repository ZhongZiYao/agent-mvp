import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * ★ 站 26：把一个 SQL 迁移文件应用到本机 PG —— <b>没有 psql 时的替代方案</b>。
 *
 * <p>用法（单文件源码模式，不需要编译）：</p>
 * <pre>
 * java -cp "$(cat target/cp-run.txt)" scripts/ApplySql.java \
 *      postgres/migrations/V5__knowledge_corpus_expansion_v2.sql
 * </pre>
 *
 * <p>⚠️ <b>为什么这个文件在 {@code scripts/} 而不是 {@code target/}</b>：
 * {@code target/} 是 gitignore 的目录，{@code mvn clean} 会把它整个删掉
 * ⇒ 文档里引用 target 下的脚本，别人照着做就会「文件不存在」。</p>
 *
 * <p>⚠️ 按分号切语句：这些迁移里没有字符串内含 {@code ';'} 的情况，
 * 且整行 {@code --} 注释会先被剥掉。</p>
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
                for (String stmt : sql.split(";")) {
                    String one = stripComments(stmt).trim();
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
            try (Statement st = c.createStatement();
                 java.sql.ResultSet rs = st.executeQuery("select count(*) from cs_knowledge")) {
                rs.next();
                System.out.println("cs_knowledge 当前条数 = " + rs.getInt(1));
            }
        }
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
