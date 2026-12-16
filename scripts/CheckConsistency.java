import com.example.mvp.service.consistency.DataConsistencyChecker;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

/**
 * ★ 站 62：<b>用生产代码跑一次数据一致性自检</b>（对着真库）。
 *
 * <p>为什么要有这个脚本：应用启动会先跑 RAG 入库（本机 embedding 慢 ⇒ 启动要等很久），
 * 自检排在它后面 ⇒ 想验证「自检在真库上真的过」不该被那件事挡住。
 * 这个脚本<b>直接调用生产类</b>（不是重抄一遍 SQL）⇒ 测的就是线上那件。</p>
 *
 * <p>用法（单文件源码模式，不需要编译）：</p>
 * <pre>
 * python scripts/make-java-args.py                              # 生成 target/java-args.txt
 * java @target/java-args.txt scripts/CheckConsistency.java
 * </pre>
 *
 * <p>⚠️ <b>为什么用 argfile 而不是 {@code -cp "$(cat target/cp-run.txt)"}</b>：
 * 本机 classpath 有 46 KB，<b>超过 Windows 命令行上限（32 767 字符）</b>
 * ⇒ 直接 {@code -cp} 会报「Argument list too long」。</p>
 *
 * <p>⚠️ 要用 <b>JDK 21</b>（主工程的 class 文件是 65.0，用 JDK 17 的 javac 会报
 * 「类文件具有错误的版本」）⇒ 先 {@code export JAVA_HOME="D:/Program Files/JAVA/jdk-21"}。</p>
 *
 * <p>★ 连接参数与 {@code application.yml} 同源（{@code MVP_DB_URL} / {@code MVP_DB_USERNAME} /
 * {@code MVP_DB_PASSWORD}），换库只要改环境变量。</p>
 */
public class CheckConsistency {

    public static void main(String[] args) {
        String url = System.getenv().getOrDefault("MVP_DB_URL",
                "jdbc:postgresql://127.0.0.1:5432/customer_service");
        String user = System.getenv().getOrDefault("MVP_DB_USERNAME", "postgres");
        String password = System.getenv().getOrDefault("MVP_DB_PASSWORD", "123456");
        DataSource dataSource = new DriverManagerDataSource(url, user, password);
        System.out.println("[check] 连库：" + url);
        // ★ 调的是生产类本身 ⇒ 跑的是线上那件（不是脚本里抄的第二份 SQL）
        new DataConsistencyChecker(dataSource).run(null);
        System.out.println("[check] 自检结束（上面的日志行就是结论："
                + "通过 = INFO「自检通过」；不通过 = ERROR「★ 数据不一致共 N 处」）");
    }
}
