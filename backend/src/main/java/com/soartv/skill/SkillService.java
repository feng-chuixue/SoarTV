package com.soartv.skill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import com.soartv.skill.entity.Skill;
import com.soartv.skill.entity.SkillVersion;
import com.soartv.skill.entity.UserSkill;
import com.soartv.skill.mapper.SkillMapper;
import com.soartv.skill.mapper.SkillVersionMapper;
import com.soartv.skill.mapper.UserSkillMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class SkillService {

    private final SkillMapper skillMapper;
    private final SkillVersionMapper versionMapper;
    private final UserSkillMapper userSkillMapper;

    /** 技能正文上限：生成任务提示词上限 64KB，留 4KB 余量。 */
    private static final int MAX_SKILL_CONTENT_CHARS = 60 * 1024;
    private static final List<String> SKILL_CATEGORIES = List.of("STORYBOARD", "INTERVIEW", "ASSET", "STORY", "GENERAL");

    public SkillService(SkillMapper skillMapper, SkillVersionMapper versionMapper, UserSkillMapper userSkillMapper) {
        this.skillMapper = skillMapper;
        this.versionMapper = versionMapper;
        this.userSkillMapper = userSkillMapper;
    }

    public List<SkillDtos.SkillView> market(Long userId, String keyword, String category) {
        LambdaQueryWrapper<Skill> query = new LambdaQueryWrapper<Skill>()
                .eq(Skill::getEnabled, 1)
                .eq(Skill::getVisibility, 1)
                .orderByDesc(Skill::getOfficial)
                .orderByDesc(Skill::getInstallCount)
                .orderByAsc(Skill::getId);
        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category)) {
            query.eq(Skill::getCategory, category.toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            query.and(w -> w.like(Skill::getName, kw).or().like(Skill::getSummary, kw)
                    .or().like(Skill::getSlug, kw));
        }
        List<Skill> skills = skillMapper.selectList(query);
        Map<Long, UserSkill> installed = installedMap(userId);
        return skills.stream().map(s -> toView(s, installed.get(s.getId()))).toList();
    }

    public SkillDtos.SkillDetail detail(Long userId, Long skillId, String requested) {
        Skill skill = requireVisible(userId, skillId);
        UserSkill mine = findInstalled(userId, skillId);
        List<SkillVersion> versions = versionMapper.selectList(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId)
                .orderByDesc(SkillVersion::getId));
        String version = requested != null && !requested.isBlank() ? requested.trim()
                : (mine == null ? skill.getLatestVersion() : mine.getVersion());
        String content = versions.stream().filter(v -> v.getVersion().equals(version))
                .map(SkillVersion::getContentMd).findFirst()
                .orElse(versions.isEmpty() ? "" : versions.get(0).getContentMd());
        List<SkillDtos.VersionView> versionViews = versions.stream()
                .map(v -> new SkillDtos.VersionView(v.getVersion(), v.getChangelog(), v.getCreatedAt()))
                .toList();
        return new SkillDtos.SkillDetail(toView(skill, mine), content, versionViews);
    }

    @Transactional
    public List<SkillDtos.MySkillView> mine(Long userId) {
        // 内置官方技能随应用发布即视为已安装：用户第一次打开技能页/画布就自动出现在「我的技能」。
        // 已经装过（含用户手动停用）的不动，不会把停用状态又改回启用。
        ensureBuiltinInstalled(userId);
        List<UserSkill> rows = userSkillMapper.selectList(new LambdaQueryWrapper<UserSkill>()
                .eq(UserSkill::getUserId, userId)
                .orderByDesc(UserSkill::getUpdatedAt));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, Skill> skills = skillMapper.selectBatchIds(rows.stream().map(UserSkill::getSkillId).toList())
                .stream().collect(Collectors.toMap(Skill::getId, s -> s));
        List<SkillDtos.MySkillView> result = new ArrayList<>();
        for (UserSkill row : rows) {
            Skill skill = skills.get(row.getSkillId());
            if (skill == null) {
                continue;
            }
            String content = contentOf(skill.getId(), row.getVersion());
            result.add(new SkillDtos.MySkillView(row.getId(), skill.getId(), skill.getSlug(), skill.getName(),
                    skill.getSummary(), skill.getCategory(), skill.getAuthor(), skill.getOfficial() == 1,
                    row.getVersion(), skill.getLatestVersion(),
                    !row.getVersion().equals(skill.getLatestVersion()),
                    row.getStatus() != null && row.getStatus() == 1, content, row.getCreatedAt()));
        }
        return result;
    }

    @Transactional
    public SkillDtos.SkillView install(Long userId, Long skillId, String version) {
        Skill skill = requireVisible(userId, skillId);
        String target = version == null || version.isBlank() ? skill.getLatestVersion() : version.trim();
        SkillVersion content = versionMapper.selectOne(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId).eq(SkillVersion::getVersion, target));
        if (content == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该技能没有版本 " + target);
        }
        UserSkill existing = findInstalled(userId, skillId);
        if (existing != null) {
            existing.setVersion(target);
            existing.setStatus(1);
            userSkillMapper.updateById(existing);
            return toView(skill, existing);
        }
        UserSkill row = new UserSkill();
        row.setUserId(userId);
        row.setSkillId(skillId);
        row.setVersion(target);
        row.setStatus(1);
        row.setSourceSkillId(skillId);
        userSkillMapper.insert(row);
        skill.setInstallCount((skill.getInstallCount() == null ? 0 : skill.getInstallCount()) + 1);
        skillMapper.updateById(skill);
        return toView(skill, row);
    }

    @Transactional
    public void setStatus(Long userId, Long skillId, Integer status) {
        UserSkill row = requireInstalled(userId, skillId);
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "状态只能是 0（停用）或 1（启用）");
        }
        row.setStatus(status);
        userSkillMapper.updateById(row);
    }

    @Transactional
    public SkillDtos.MySkillView rollback(Long userId, Long skillId, String version) {
        UserSkill row = requireInstalled(userId, skillId);
        String target = version == null ? "" : version.trim();
        SkillVersion content = versionMapper.selectOne(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId).eq(SkillVersion::getVersion, target));
        if (content == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该技能没有版本 " + target);
        }
        row.setVersion(target);
        userSkillMapper.updateById(row);
        return mine(userId).stream().filter(m -> m.skillId().equals(skillId)).findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND));
    }

    @Transactional
    public SkillDtos.SkillView fork(Long userId, Long skillId) {
        Skill source = requireVisible(userId, skillId);
        if (source.getOwnerId() != null && source.getOwnerId().equals(userId)) {
            throw new BizException(ErrorCode.CONFLICT, "这已经是你的私有技能");
        }
        SkillVersion latest = versionMapper.selectOne(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId).eq(SkillVersion::getVersion, source.getLatestVersion()));
        if (latest == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "源技能缺少内容");
        }
        Skill copy = new Skill();
        copy.setSlug(source.getSlug() + "-u" + userId + "-" + Long.toString(System.currentTimeMillis(), 36));
        copy.setName(source.getName() + " · 我的版本");
        copy.setSummary(source.getSummary());
        copy.setCategory(source.getCategory());
        copy.setAuthor("我");
        copy.setOfficial(0);
        copy.setVisibility(0);
        copy.setLatestVersion("1.0.0");
        copy.setRequiredCapabilities(source.getRequiredCapabilities());
        copy.setEnabled(1);
        copy.setOwnerId(userId);
        copy.setInstallCount(0);
        skillMapper.insert(copy);

        SkillVersion version = new SkillVersion();
        version.setSkillId(copy.getId());
        version.setVersion("1.0.0");
        version.setChangelog("复制自「" + source.getName() + "」v" + source.getLatestVersion());
        version.setContentMd(latest.getContentMd());
        versionMapper.insert(version);

        UserSkill row = new UserSkill();
        row.setUserId(userId);
        row.setSkillId(copy.getId());
        row.setVersion("1.0.0");
        row.setStatus(1);
        row.setSourceSkillId(source.getId());
        userSkillMapper.insert(row);
        return toView(copy, row);
    }

    /**
     * 导入本地 Markdown 技能：正文作为一个私有技能版本落库，并自动安装给当前用户。
     *
     * <p>同名判定只看当前用户的私有技能（visibility=0 且 ownerId=userId），
     * 绝不读取或改动官方技能。同名且 updateIfExists=true 时只追加新版本，不新建技能。
     */
    @Transactional
    public SkillDtos.SkillView importSkill(Long userId, SkillDtos.ImportRequest req) {
        if (req == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "导入请求不能为空");
        }
        String name = req.name() == null ? "" : req.name().trim();
        if (name.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能名称不能为空");
        }
        if (name.length() > 128) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能名称不能超过 128 个字符");
        }
        String contentMd = req.contentMd();
        if (contentMd == null || contentMd.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能正文不能为空");
        }
        if (contentMd.length() > MAX_SKILL_CONTENT_CHARS) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能正文不能超过 60KB（生成任务提示词上限 64KB）");
        }
        String category = req.category() == null ? "" : req.category().trim().toUpperCase(java.util.Locale.ROOT);
        if (category.isEmpty()) {
            category = "STORYBOARD";
        }
        if (!SKILL_CATEGORIES.contains(category)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能分类只能是 " + String.join("/", SKILL_CATEGORIES));
        }
        String version = req.version() == null || req.version().isBlank() ? "1.0.0" : req.version().trim();
        if (version.length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "版本号不能超过 32 个字符");
        }
        String summary = req.summary() == null || req.summary().isBlank() ? null : req.summary().trim();
        if (summary != null && summary.length() > 512) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能简介不能超过 512 个字符");
        }

        Skill existing = findOwnedByName(userId, name);
        if (existing != null) {
            if (!Boolean.TRUE.equals(req.updateIfExists())) {
                throw new BizException(ErrorCode.CONFLICT, "已有同名技能：" + name);
            }
            String nextVersion = bumpPatch(existing.getLatestVersion());
            SkillVersion fresh = new SkillVersion();
            fresh.setSkillId(existing.getId());
            fresh.setVersion(nextVersion);
            fresh.setChangelog("导入更新");
            fresh.setContentMd(contentMd);
            versionMapper.insert(fresh);
            existing.setLatestVersion(nextVersion);
            skillMapper.updateById(existing);
            UserSkill row = findInstalled(userId, existing.getId());
            if (row == null) {
                row = new UserSkill();
                row.setUserId(userId);
                row.setSkillId(existing.getId());
                row.setVersion(nextVersion);
                row.setStatus(1);
                row.setSourceSkillId(existing.getId());
                userSkillMapper.insert(row);
            } else {
                row.setVersion(nextVersion);
                userSkillMapper.updateById(row);
            }
            return toView(existing, row);
        }

        Skill skill = new Skill();
        skill.setSlug(importSlug(name));
        skill.setName(name);
        skill.setSummary(summary);
        skill.setCategory(category);
        skill.setAuthor("我");
        skill.setOfficial(0);
        skill.setVisibility(0);
        skill.setLatestVersion(version);
        skill.setRequiredCapabilities(null);
        skill.setEnabled(1);
        skill.setOwnerId(userId);
        skill.setInstallCount(1);
        skillMapper.insert(skill);

        SkillVersion first = new SkillVersion();
        first.setSkillId(skill.getId());
        first.setVersion(version);
        first.setChangelog("导入");
        first.setContentMd(contentMd);
        versionMapper.insert(first);

        UserSkill row = new UserSkill();
        row.setUserId(userId);
        row.setSkillId(skill.getId());
        row.setVersion(version);
        row.setStatus(1);
        row.setSourceSkillId(skill.getId());
        userSkillMapper.insert(row);
        return toView(skill, row);
    }

    /** 当前用户的私有同名技能；官方技能不参与同名判定。 */
    private Skill findOwnedByName(Long userId, String name) {
        List<Skill> rows = skillMapper.selectList(new LambdaQueryWrapper<Skill>()
                .eq(Skill::getVisibility, 0)
                .eq(Skill::getOwnerId, userId)
                .eq(Skill::getName, name)
                .orderByAsc(Skill::getId));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** slug = 名称的 ASCII 安全串 + base36 时间戳（中文名不会产出空 slug，也不易撞号）。 */
    private String importSlug(String name) {
        StringBuilder ascii = new StringBuilder();
        for (char c : name.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                ascii.append(c);
            } else if (ascii.length() > 0 && ascii.charAt(ascii.length() - 1) != '-') {
                ascii.append('-');
            }
        }
        String base = ascii.length() > 40 ? ascii.substring(0, 40) : ascii.toString();
        base = base.replaceAll("-+$", "");
        if (base.isEmpty()) {
            base = "skill";
        }
        return base + "-" + Long.toString(System.currentTimeMillis(), 36);
    }

    /** 仅私有技能允许改内容；每次保存生成一个新版本，历史版本可用于回退。 */
    @Transactional
    public SkillDtos.SkillDetail updateContent(Long userId, Long skillId, String contentMd, String changelog) {
        Skill skill = requireOwned(userId, skillId);
        if (contentMd == null || contentMd.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能内容不能为空");
        }
        String next = bumpPatch(skill.getLatestVersion());
        SkillVersion version = new SkillVersion();
        version.setSkillId(skillId);
        version.setVersion(next);
        version.setChangelog(changelog == null || changelog.isBlank() ? "编辑后保存" : changelog);
        version.setContentMd(contentMd);
        versionMapper.insert(version);
        skill.setLatestVersion(next);
        skillMapper.updateById(skill);
        UserSkill row = findInstalled(userId, skillId);
        if (row != null) {
            row.setVersion(next);
            userSkillMapper.updateById(row);
        }
        return detail(userId, skillId, null);
    }

    @Transactional
    public void uninstall(Long userId, Long skillId) {
        Skill skill = skillMapper.selectById(skillId);
        // 官方技能（含随应用内置的官方技能包）不可删除：用户只能停用，或复制为我的版本后再改副本。
        if (skill != null && skill.getOfficial() != null && skill.getOfficial() == 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "官方技能不可卸载，可以在「我的技能」里停用");
        }
        UserSkill row = findInstalled(userId, skillId);
        if (row == null) {
            return;
        }
        userSkillMapper.deleteById(row.getId());
        if (skill != null && skill.getInstallCount() != null && skill.getInstallCount() > 0) {
            skill.setInstallCount(skill.getInstallCount() - 1);
            skillMapper.updateById(skill);
        }
    }

    /** 生成任务套用技能时取指令正文；必须是当前用户已启用安装的技能。 */
    public String instruction(Long userId, Long skillId) {
        UserSkill row = findInstalled(userId, skillId);
        if (row == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请先在技能市场安装该技能");
        }
        if (row.getStatus() == null || row.getStatus() != 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "该技能已停用，启用后再试");
        }
        String content = contentOf(skillId, row.getVersion());
        if (content == null || content.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "技能内容为空");
        }
        return content;
    }

    /** 内置官方技能自动安装：只补缺，已有记录一律不动（用户停用的保持停用）。 */
    private void ensureBuiltinInstalled(Long userId) {
        for (String slug : SkillPackageBootstrap.BUILTIN_SLUGS) {
            Skill skill = skillMapper.selectOne(new LambdaQueryWrapper<Skill>().eq(Skill::getSlug, slug));
            if (skill == null || skill.getEnabled() == null || skill.getEnabled() != 1) {
                continue;
            }
            if (findInstalled(userId, skill.getId()) != null) {
                continue;
            }
            // 复用 install：自动用最新版本、置启用、写 sourceSkillId 并累加安装数
            install(userId, skill.getId(), null);
        }
    }

    private Map<Long, UserSkill> installedMap(Long userId) {
        List<UserSkill> rows = userSkillMapper.selectList(new LambdaQueryWrapper<UserSkill>()
                .eq(UserSkill::getUserId, userId));
        return rows.stream().collect(Collectors.toMap(UserSkill::getSkillId, r -> r, (a, b) -> a, LinkedHashMap::new));
    }

    private UserSkill findInstalled(Long userId, Long skillId) {
        return userSkillMapper.selectOne(new LambdaQueryWrapper<UserSkill>()
                .eq(UserSkill::getUserId, userId).eq(UserSkill::getSkillId, skillId));
    }

    private UserSkill requireInstalled(Long userId, Long skillId) {
        UserSkill row = findInstalled(userId, skillId);
        if (row == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "尚未安装该技能");
        }
        return row;
    }

    private Skill requireVisible(Long userId, Long skillId) {
        Skill skill = skillMapper.selectById(skillId);
        if (skill == null || skill.getEnabled() == null || skill.getEnabled() != 1) {
            throw new BizException(ErrorCode.NOT_FOUND, "技能不存在或已下架");
        }
        boolean privateOwned = skill.getVisibility() != null && skill.getVisibility() == 0
                && skill.getOwnerId() != null && skill.getOwnerId().equals(userId);
        if (skill.getVisibility() != null && skill.getVisibility() == 0 && !privateOwned) {
            throw new BizException(ErrorCode.NOT_FOUND, "技能不存在或已下架");
        }
        return skill;
    }

    private Skill requireOwned(Long userId, Long skillId) {
        Skill skill = skillMapper.selectById(skillId);
        if (skill == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "技能不存在");
        }
        if (skill.getOwnerId() == null || !skill.getOwnerId().equals(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "官方技能不可直接修改，请先复制为我的版本");
        }
        return skill;
    }

    private String contentOf(Long skillId, String version) {
        SkillVersion v = versionMapper.selectOne(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId).eq(SkillVersion::getVersion, version));
        return v == null ? "" : v.getContentMd();
    }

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

    private SkillDtos.SkillView toView(Skill skill, UserSkill mine) {
        List<String> caps = skill.getRequiredCapabilities() == null || skill.getRequiredCapabilities().isBlank()
                ? List.of()
                : Arrays.stream(skill.getRequiredCapabilities().split(","))
                        .map(String::trim).filter(s -> !s.isEmpty())
                        .sorted(Comparator.naturalOrder()).toList();
        return new SkillDtos.SkillView(skill.getId(), skill.getSlug(), skill.getName(), skill.getSummary(),
                skill.getCategory(), skill.getAuthor(), skill.getOfficial() != null && skill.getOfficial() == 1,
                skill.getLatestVersion(), caps, skill.getInstallCount() == null ? 0 : skill.getInstallCount(),
                mine != null, mine == null ? null : mine.getVersion(),
                mine != null && mine.getStatus() != null && mine.getStatus() == 1);
    }
}
