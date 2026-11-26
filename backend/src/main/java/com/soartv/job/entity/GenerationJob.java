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
    private Integer retryCount;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
}
