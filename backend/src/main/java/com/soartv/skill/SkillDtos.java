package com.soartv.skill;

import java.time.LocalDateTime;
import java.util.List;

public final class SkillDtos {

    private SkillDtos() {
    }

    public record SkillView(Long id, String slug, String name, String summary, String category, String author,
                            boolean official, String latestVersion, List<String> requiredCapabilities,
                            int installCount, boolean installed, String installedVersion, boolean enabled) {
    }

    public record VersionView(String version, String changelog, LocalDateTime createdAt) {
    }

    public record SkillDetail(SkillView skill, String contentMd, List<VersionView> versions) {
    }

    public record MySkillView(Long userSkillId, Long skillId, String slug, String name, String summary,
                              String category, String author, boolean official, String version,
                              String latestVersion, boolean hasUpdate, boolean enabled,
                              String contentMd, LocalDateTime installedAt) {
    }

    public record InstallRequest(String version) {
    }

    public record StatusRequest(Integer status) {
    }

    public record ContentRequest(String contentMd, String changelog) {
    }
}
