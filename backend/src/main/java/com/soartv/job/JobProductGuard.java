package com.soartv.job;

/**
 * 生成产物归属校验。
 *
 * <p>硬性规则（AGENTS.md 第 3.5 节）：生成结果回填节点时，<b>只有资产名里带着本次任务号</b>
 * （如「生成的视频 #34」）的产物，才允许覆盖节点的 url / assetId。
 *
 * <p>为什么必须校验：协同对齐补下载素材、素材入库都会占用 asset id，一旦
 * {@code job.resultAssetId} 被错位关联到别的素材（甚至是旧项目同号视频），
 * 不加校验的回填会把那张旧素材顶掉节点上刚生成的新片，画面上看起来就是
 * 「生成的视频被别的节点替换了」。启动收尾（{@code JobService.restoreNode}）和
 * 「查询结果」（{@code JobExecutor.refillNodeFromJob}）都必须走这里，不能各写一套。
 */
public final class JobProductGuard {

    private JobProductGuard() {
    }

    /**
     * 资产是不是这条任务真正产出的：名字里带着 {@code #任务号}。
     *
     * <p>任务号按完整数字匹配：{@code #3} 不能命中 {@code #34}（否则任务 3 会认领任务 34 的产物，
     * 又是一次错位覆盖）。
     *
     * @param jobId     任务 id（允许 null，返回 false）
     * @param assetName 资产名（允许 null，返回 false）
     */
    public static boolean belongsTo(Long jobId, String assetName) {
        if (jobId == null || assetName == null) {
            return false;
        }
        String tag = "#" + jobId;
        int at = assetName.indexOf(tag);
        while (at >= 0) {
            int after = at + tag.length();
            if (after >= assetName.length() || !Character.isDigit(assetName.charAt(after))) {
                return true;
            }
            at = assetName.indexOf(tag, at + 1);
        }
        return false;
    }
}
