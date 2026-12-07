package com.soartv.skill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.skill.entity.Skill;
import com.soartv.skill.entity.SkillVersion;
import com.soartv.skill.mapper.SkillMapper;
import com.soartv.skill.mapper.SkillVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 内置官方技能包：正文随应用发布（classpath:skills/*.md），启动时确保库里是官方技能的最新版本。
 *
 * <p>为什么走启动同步而不是迁移脚本：
 * <ul>
 *   <li>正文 20–40KB，写进 SQL 迁移既难审阅也不便改；</li>
 *   <li>改版只改 md，启动时按内容比对自动 bump 版本，无需手写 INSERT；</li>
 *   <li>MySQL 与本地 H2（两套迁移目录）都走同一条路，不会漏一边。</li>
 * </ul>
 *
 * <p>权限边界：
 * <ul>
 *   <li>{@code official=1}、{@code visibility=1}、{@code ownerId=null}：用户改不了（
 *       {@code SkillService.updateContent} 要求 owner），也删不掉（{@link SkillService#uninstall}
 *       拒绝卸载官方技能，只能停用）；</li>
 *   <li>正文变化时新增版本并 bump，旧版本保留可回退；已安装的用户不会被动升级，
 *       市场里显示「可更新」，由用户自己点升级；</li>
 *   <li>slug 已被非官方技能占用时跳过，绝不覆盖用户私有技能。</li>
 * </ul>
 */
@Configuration
public class SkillPackageBootstrap {

    private static final Logger log = LoggerFactory.getLogger(SkillPackageBootstrap.class);

    /** 内置技能：slug 固定（老用户升级时靠它命中同一条），正文以 classpath 资源为准。 */
    private record Package(String slug, String name, String summary, String category, String resource) {
    }

    private static final List<Package> PACKAGES = List.of(
            new Package("storyboard-exec", "分镜执行 · SoarTV",
                    "读剧本与场景图，输出镜头表、导演台摆位与白膜录制脚本；含完整分镜规则与约束",
                    "STORYBOARD", "skills/storyboard-exec.md"),
            new Package("scene-extraction-exec", "场景与资产 · SoarTV",
                    "从剧本提取人物/场景/道具，输出资产提示词与空间骨架；只交提示词，不交场次表",
                    "ASSET", "skills/scene-extraction-exec.md")
    );

    /** 内置技能的 slug：SkillService 据此给用户自动安装（补缺、不覆盖已停用状态）。 */
    public static final List<String> BUILTIN_SLUGS =
            PACKAGES.stream().map(Package::slug).toList();

    @Bean
    public ApplicationRunner seedSkillPackages(SkillMapper skillMapper, SkillVersionMapper versionMapper) {
        return args -> {
            for (Package pkg : PACKAGES) {
                try {
                    sync(pkg, skillMapper, versionMapper);
                } catch (Exception e) {
                    // 内置技能同步失败不能挡住应用启动：技能页少了包，应用仍要能用
                    log.error("内置技能同步失败 slug={}", pkg.slug(), e);
                }
            }
        };
    }

    private void sync(Package pkg, SkillMapper skillMapper, SkillVersionMapper versionMapper) {
        String content = readResource(pkg.resource());
        if (content == null || content.isBlank()) {
            log.warn("内置技能正文为空，跳过 slug={} resource={}", pkg.slug(), pkg.resource());
            return;
        }
        Skill existing = skillMapper.selectOne(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getSlug, pkg.slug()));
        if (existing == null) {
            Skill skill = new Skill();
            skill.setSlug(pkg.slug());
            skill.setName(pkg.name());
            skill.setSummary(pkg.summary());
            skill.setCategory(pkg.category());
            skill.setAuthor("SoarTV");
            skill.setOfficial(1);
            skill.setVisibility(1);
            skill.setLatestVersion("1.0.0");
            skill.setRequiredCapabilities("TEXT");
            skill.setEnabled(1);
            skill.setOwnerId(null);
            skill.setInstallCount(0);
            skillMapper.insert(skill);
            insertVersion(versionMapper, skill.getId(), "1.0.0", "内置技能", content);
            log.info("内置官方技能已写入 slug={} v1.0.0（{} 字符）", pkg.slug(), content.length());
            return;
        }
        if (!Integer.valueOf(1).equals(existing.getOfficial())) {
            log.warn("slug 已被非官方技能占用，跳过内置技能 slug={}", pkg.slug());
            return;
        }
        // 官方技能：始终可见、可用、归属为官方（ownerId 为空，用户改不到）
        boolean metaChanged = false;
        if (!pkg.name().equals(existing.getName())) {
            existing.setName(pkg.name());
            metaChanged = true;
        }
        if (!pkg.summary().equals(existing.getSummary())) {
            existing.setSummary(pkg.summary());
            metaChanged = true;
        }
        if (!pkg.category().equals(existing.getCategory())) {
            existing.setCategory(pkg.category());
            metaChanged = true;
        }
        if (existing.getVisibility() == null || existing.getVisibility() != 1) {
            existing.setVisibility(1);
            metaChanged = true;
        }
        if (existing.getEnabled() == null || existing.getEnabled() != 1) {
            existing.setEnabled(1);
            metaChanged = true;
        }
        if (existing.getOwnerId() != null) {
            existing.setOwnerId(null);
            metaChanged = true;
        }
        String latest = existing.getLatestVersion();
        String current = latest == null ? "" : contentOf(versionMapper, existing.getId(), latest);
        if (!content.equals(current)) {
            String next = bumpPatch(latest);
            insertVersion(versionMapper, existing.getId(), next, "官方更新：随应用发布的正文变更", content);
            existing.setLatestVersion(next);
            metaChanged = true;
            log.info("内置官方技能已更新 slug={} {} → v{}", pkg.slug(), latest, next);
        }
        if (metaChanged) {
            skillMapper.updateById(existing);
        }
    }

    private void insertVersion(SkillVersionMapper versionMapper, Long skillId, String version,
                               String changelog, String content) {
        SkillVersion row = new SkillVersion();
        row.setSkillId(skillId);
        row.setVersion(version);
        row.setChangelog(changelog);
        row.setContentMd(content);
        versionMapper.insert(row);
    }

    private String contentOf(SkillVersionMapper versionMapper, Long skillId, String version) {
        SkillVersion row = versionMapper.selectOne(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId)
                .eq(SkillVersion::getVersion, version));
        return row == null || row.getContentMd() == null ? "" : row.getContentMd();
    }

    /** 与 SkillService 同款 patch 递增：1.0.0 → 1.0.1。 */
    private String bumpPatch(String version) {
        if (version == null || version.isBlank()) {
            return "1.0.0";
        }
        String[] parts = version.split("\\.");
        try {
            int patch = parts.length >= 3 ? Integer.parseInt(parts[2]) : 0;
            return parts[0] + "." + parts[1] + "." + (patch + 1);
        } catch (NumberFormatException e) {
            return version + ".1";
        }
    }

    private String readResource(String path) {
        ClassPathResource resource = new ClassPathResource(path);
        if (!resource.exists()) {
            return null;
        }
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("读取内置技能正文失败 resource={}", path, e);
            return null;
        }
    }
}