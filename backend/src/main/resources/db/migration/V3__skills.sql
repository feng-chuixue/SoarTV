-- 技能（Skills）：把创作方法沉淀为可安装、可版本回退的能力包
CREATE TABLE skill (
    id                     BIGINT       NOT NULL AUTO_INCREMENT,
    slug                   VARCHAR(64)  NOT NULL COMMENT '稳定标识',
    name                   VARCHAR(128) NOT NULL,
    summary                VARCHAR(512) NULL,
    category               VARCHAR(32)  NOT NULL DEFAULT 'GENERAL' COMMENT 'STORYBOARD/INTERVIEW/ASSET/STORY/GENERAL',
    author                 VARCHAR(64)  NOT NULL DEFAULT 'SoarTV',
    official               TINYINT      NOT NULL DEFAULT 1 COMMENT '1 官方 0 用户私有',
    visibility             TINYINT      NOT NULL DEFAULT 1 COMMENT '1 市场可见 0 私有',
    latest_version         VARCHAR(32)  NOT NULL,
    required_capabilities  VARCHAR(128) NULL COMMENT 'TEXT,IMAGE,VIDEO,AUDIO 逗号分隔',
    enabled                TINYINT      NOT NULL DEFAULT 1,
    owner_id               BIGINT       NULL COMMENT '私有副本归属用户',
    install_count          INT          NOT NULL DEFAULT 0,
    created_at             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_skill_slug (slug),
    KEY idx_skill_owner (owner_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '技能';

CREATE TABLE skill_version (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    skill_id   BIGINT      NOT NULL,
    version    VARCHAR(32) NOT NULL,
    changelog  VARCHAR(512) NULL,
    content_md MEDIUMTEXT  NOT NULL,
    created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_skill_version (skill_id, version),
    KEY idx_version_skill (skill_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '技能版本';

CREATE TABLE user_skill (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    user_id         BIGINT      NOT NULL,
    skill_id        BIGINT      NOT NULL,
    version         VARCHAR(32) NOT NULL,
    status          TINYINT     NOT NULL DEFAULT 1 COMMENT '1 启用 0 停用',
    source_skill_id BIGINT      NULL COMMENT '由哪个技能复制而来',
    created_at      DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_skill (user_id, skill_id),
    KEY idx_user_skill_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT '用户已安装技能';

-- 官方技能：双镜头文字分镜
INSERT INTO skill (slug, name, summary, category, author, official, latest_version, required_capabilities, install_count)
VALUES ('two-shot-storyboard', '双镜头文字分镜',
        '把一个场景拆成两个镜头，逐镜写清画面、声音与待确认项，适合 8 秒以内的短片开场。',
        'STORYBOARD', 'SoarTV', 1, '1.1.0', 'TEXT', 128);

INSERT INTO skill_version (skill_id, version, changelog, content_md)
SELECT id, '1.0.0', '首个版本：两镜拆分与画面/声音双栏输出',
       '## 双镜头文字分镜 v1.0

你是一名分镜师。请把一个场景拆成**恰好两个镜头**，每镜不超过 4 秒。

### 输出结构
1. **镜头一 / 镜头二**：各写景别（远/全/中/近/特）、机位、运镜。
2. **画面**：主体动作 + 环境细节 + 光源方向，只写摄影机能拍到的东西。
3. **声音**：环境音、动作音、是否需要旁白；旁白给出逐字稿。
4. **待确认项**：列出需要创作者拍板的选择（例如道具、服装、时间）。

### 约束
- 不要写心理描写与比喻，不要用「仿佛」「似乎」。
- 两个镜头必须有视觉上的因果关系，不能是并列的两张图。
- 单镜信息量以 3 秒内可读完为准。'
FROM skill WHERE slug = 'two-shot-storyboard';

INSERT INTO skill_version (skill_id, version, changelog, content_md)
SELECT id, '1.1.0', '补充：镜头间必须给出可见的动接动/静接静依据',
       '## 双镜头文字分镜 v1.1

你是一名分镜师。请把一个场景拆成**恰好两个镜头**，每镜不超过 4 秒。

### 输出结构
1. **镜头一 / 镜头二**：各写景别（远/全/中/近/特）、机位、运镜。
2. **画面**：主体动作 + 环境细节 + 光源方向，只写摄影机能拍到的东西。
3. **声音**：环境音、动作音、是否需要旁白；旁白给出逐字稿。
4. **剪辑依据**：说明两镜之间是动接动、静接静还是动作匹配，剪点落在哪一帧。
5. **待确认项**：列出需要创作者拍板的选择（例如道具、服装、时间）。

### 约束
- 不要写心理描写与比喻，不要用「仿佛」「似乎」。
- 两个镜头必须有视觉上的因果关系，不能是并列的两张图。
- 单镜信息量以 3 秒内可读完为准。
- 若两镜无法构成连续性，直接指出并给出替代方案。'
FROM skill WHERE slug = 'two-shot-storyboard';

-- 官方技能：采访提纲
INSERT INTO skill (slug, name, summary, category, author, official, latest_version, required_capabilities, install_count)
VALUES ('interview-outline', '采访提纲',
        '为一次采访准备三个开放问题、条件追问分支，以及补拍与授权清单。',
        'INTERVIEW', 'SoarTV', 1, '1.0.0', 'TEXT', 96);

INSERT INTO skill_version (skill_id, version, changelog, content_md)
SELECT id, '1.0.0', '首个版本：三主问 + 条件追问 + 补拍授权清单',
       '## 采访提纲 v1.0

### 输出结构
1. **三个开放问题**：每个问题都要求对方讲过程而非结论，禁止是非题。
2. **条件追问**：给每个主问题准备两条分支——对方答得空泛时怎么逼细节，对方回避时怎么绕回来。
3. **补拍清单**：采访之外需要补的画面（环境、手部动作、物件特写），各写拍摄条件。
4. **授权清单**：需要对方书面同意的内容（肖像、声音、场地、第三方素材）。

### 约束
- 问题一次只问一件事，单句不超过 25 字。
- 不用「你怎么看」这类空问题。
- 标注每个问题的预期时长，总时长控制在约定时间内。'
FROM skill WHERE slug = 'interview-outline';

-- 官方技能：素材清单整理
INSERT INTO skill (slug, name, summary, category, author, official, latest_version, required_capabilities, install_count)
VALUES ('asset-checklist', '素材清单整理',
        '把一堆散乱素材整理成用途分类、授权记录、时长与声音缺口的可执行清单。',
        'ASSET', 'SoarTV', 1, '1.0.0', 'TEXT', 74);

INSERT INTO skill_version (skill_id, version, changelog, content_md)
SELECT id, '1.0.0', '首个版本：用途/授权/时长/声音缺口四栏',
       '## 素材清单整理 v1.0

### 输出结构（表格）
| 素材 | 用途 | 授权状态 | 时长/尺寸 | 声音 | 缺口 |

1. **用途**：按片头、主体、转场、结尾归类，一个素材只归一类。
2. **授权状态**：自有 / 已授权 / 待授权 / 不可用，未知一律标「待授权」。
3. **声音缺口**：列出需要补录的旁白、环境音、音乐，给出时长需求。
4. **结论**：先给三句话总结——能用多少、缺什么、最大风险是什么。

### 约束
- 不要编造素材信息，缺失就写「未提供」。
- 授权不明的素材不得进入「可用」列。'
FROM skill WHERE slug = 'asset-checklist';

-- 官方技能：短剧三幕结构
INSERT INTO skill (slug, name, summary, category, author, official, latest_version, required_capabilities, install_count)
VALUES ('short-drama-three-act', '短剧三幕结构',
        '按钩子—升级—反转把短剧拆成三幕，标注每幕时长、冲突与结尾钩子。',
        'STORY', 'SoarTV', 1, '1.0.0', 'TEXT', 152);

INSERT INTO skill_version (skill_id, version, changelog, content_md)
SELECT id, '1.0.0', '首个版本：三幕配比 + 每幕冲突与钩子',
       '## 短剧三幕结构 v1.0

### 输出结构
1. **一句话故事**：主角 + 欲望 + 阻碍 + 代价，一句话写完。
2. **第一幕（0–15%）**：前 3 秒必须出现冲突信号，写明钩子是什么。
3. **第二幕（15–80%）**：至少两次升级，每次升级都要让主角付出新代价。
4. **第三幕（80–100%）**：反转必须在前文有伏笔，列出伏笔位置。
5. **每幕字段**：时长、场景、冲突、角色变化、结尾钩子。

### 约束
- 不写人物小传，只写能拍出来的动作与台词。
- 每幕结尾必须留一个未解决的问题。
- 反转不得依赖巧合或未出现过的信息。'
FROM skill WHERE slug = 'short-drama-three-act';

-- 官方技能：镜头提示词规范
INSERT INTO skill (slug, name, summary, category, author, official, latest_version, required_capabilities, install_count)
VALUES ('shot-prompt-spec', '镜头提示词规范',
        '把一句创意改写成可交给视频模型的结构化提示词：主体、动作、镜头、光线、风格、负面项。',
        'GENERAL', 'SoarTV', 1, '1.0.0', 'TEXT,VIDEO', 210);

INSERT INTO skill_version (skill_id, version, changelog, content_md)
SELECT id, '1.0.0', '首个版本：六段式提示词 + 负面项',
       '## 镜头提示词规范 v1.0

### 输出结构
1. **主体**：谁/什么，外观特征两个以内，多了会稀释注意力。
2. **动作**：一个持续动作，写清起止状态。
3. **镜头**：景别 + 机位 + 运镜（推/拉/摇/移/跟），只选一个运镜。
4. **光线**：光源方向 + 色温 + 明暗对比。
5. **风格**：介质与质感（胶片、数字、纪录片），不要堆砌艺术家名。
6. **负面项**：明确不要出现的东西（水印、文字、多手、畸变）。

### 约束
- 总长控制在 120 字以内，超出后模型会忽略后段。
- 不写「高清」「4K」「 masterpiece」这类无效词。
- 中文提示词里不要混入英文标签，除非模型要求。'
FROM skill WHERE slug = 'shot-prompt-spec';
