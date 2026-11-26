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

    public List<SkillDtos.MySkillView> mine(Long userId) {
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
        UserSkill row = findInstalled(userId, skillId);
        if (row == null) {
            return;
        }
        userSkillMapper.deleteById(row.getId());
        Skill skill = skillMapper.selectById(skillId);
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
