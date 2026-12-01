package com.soartv.job.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("generation_job")
public class GenerationJob {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long projectId;
    private Long canvasId;
    private String nodeKey;
    private String capability;
    private Long channelId;
    private String modelKey;
    private String prompt;
    private String params;
    private String status;
    private Integer progress;
    private String resultText;
    private Long resultAssetId;
    private String errorMessage;
    /** 1 = 已从画布任务列表清除（任务中心仍可见） */
    private Integer cleared;
    /** 1 = 协作者在对方机器发起，本机只镜像展示（不执行、不可取消） */
    private Integer remote;
    /** 镜像任务的产物地址：本机没有这条资产记录，url 只能跟着 node 事件带过来 */
    private String remoteUrl;
    /** 上游异步任务 id：应用重启/失败后可以按它重新查询结果 */
    private String remoteTaskId;
    private Integer retryCount;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
}
