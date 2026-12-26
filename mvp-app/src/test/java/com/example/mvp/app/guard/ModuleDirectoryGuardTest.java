package com.example.mvp.app.guard;

import com.example.mvp.core.support.RepoPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 架构守卫⑥：<b>Maven 模块目录不得被前端工程占用</b>。
 *
 * <h3>它防的是什么（本项目真踩过）</h3>
 * <p>批次 7 把后端管理台模块放进 {@code mvp-admin/}，而那个目录<b>已经是前端管理台工程</b>
 * （Vue3 + Vite）⇒ 结果一个目录里同时有 {@code pom.xml} 与 {@code package.json}、
 * 后端源码插进前端的 {@code src/} 里。</p>
 * <p>⇒ 前端构建不会炸（Vite 只看 {@code .ts/.vue}），但这个布局不可接受：
 * 构建产物、忽略规则、CI 步骤全要特判 ⇒ 后端模块最终改名 {@code mvp-admin-api}。</p>
 */
class ModuleDirectoryGuardTest {

    @Test
    @DisplayName("★ 模块目录里不许混进前端工程（package.json）")
    void moduleDirectoriesAreNotFrontendProjects() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path module : RepoPaths.moduleDirs()) {
            if (Files.exists(module.resolve("package.json"))) {
                violations.add(module.getFileName() + " —— 同时是 Maven 模块与前端工程（package.json 存在）");
            }
        }
        assertTrue(violations.isEmpty(),
                "★ 模块目录与前端工程撞名了（后端模块要改名，或前端工程要挪位置）：\\n  "
                        + String.join("\\n  ", violations));
    }

    @Test
    @DisplayName("★ 前端工程目录不得出现在父 POM 的 modules 里")
    void frontendProjectsAreNotMavenModules() throws IOException {
        String parent = Files.readString(RepoPaths.at("pom.xml"));
        List<String> violations = new ArrayList<>();
        for (String frontend : List.of("mvp-admin", "mvp-web")) {
            if (parent.contains("<module>" + frontend + "</module>")) {
                violations.add(frontend + " —— 前端工程被登记成了 Maven 模块");
            }
        }
        assertTrue(violations.isEmpty(),
                "★ 前端工程被登记成了 Maven 模块：\\n  " + String.join("\\n  ", violations));
    }
}
