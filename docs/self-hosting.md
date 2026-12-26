# StageLink 服主指南

同一局域网或虚拟组网的朋友可以先试[好友直连](stagelink.md)。以下服务都可选，分别解决存歌、网络不通和大场放映的问题。请按实际需要开启，先确认服务商费用、媒体分发权限和带宽。

## 放在哪里

- 单人房主进入 **设置 → 联机与同屏 → 服主服务**，选服务、填写地址和凭据、确认保存。每项单独替换。本地实例所有存档共用这个配置。重新配置需重新输入密钥。
- 专用服复制[配置示例](stagelink-server.properties.example)到服务端 `config/miningqwq/stagelink-server.properties`，编辑后重启。管理员可在游戏里检测服务。远程玩家不能用表单改写专用服密钥。
- 使用 UTF-8。配置文件包含明文密钥，限制系统读取权限，不放进整合包、存档或公开仓库。服务端向有权限的客户端下发短效凭据和地址，勿转发。公网服务使用有效的 HTTPS 或 TLS 证书。HTTP 服务地址仅接受测试用的 `127.0.0.1`。

## 存歌用 S3 或 R2

1. 建独立存储桶，生成只用于该桶的对象读写凭据，允许读元数据和删除测试对象。在向导填 S3 API 根地址、桶名、区域、Access Key ID 和 Secret Access Key。R2 区域用 `auto`。根地址不含桶名，使用路径式寻址。[R2 操作说明](https://developers.cloudflare.com/r2/api/s3/presigned-urls/)和 [S3 查询签名说明](https://docs.aws.amazon.com/AmazonS3/latest/API/sigv4-query-string-auth.html)。
2. 留空公开下载地址时服务器生成有效期 300 秒的签名链接。设置 `s3.publicBaseUrl` 会允许用公开地址读取 `/assets/<摘要>.<扩展名>`。本机下载始终校验文件头、大小和 SHA-256。上传使用条件写入，兼容服务须支持 `If-None-Match: *`。默认对 R2 省略上传校验头，其他存储可按服务能力设 `s3.checksum`。
3. 点「测试读写」，服务器写入随机 16 字节，读回比对，再删除该探针。出现清理错误时检查桶中 `assets/check-*.bin`。若提示权限或协议错误，请检查区域、主机时钟、桶权限、条件写入和代理。公开域名还需正确转发对象路径。
4. 本机房主或 OP 再到「云端曲库」允许分享新歌，之后才导入音乐。每首上限 1 至 128 MiB，默认 128 MiB。每个上传者每小时最多预留 1 GiB。观众另行选择允许下载。请自行管理桶内对象和保留周期。

## 网络受限时使用 TURN

任选一种。Cloudflare 模式填 TURN Key ID 和 API Token，由服务器请求有效期一小时的临时凭据。[Cloudflare 凭据说明](https://developers.cloudflare.com/realtime/turn/generate-credentials/)。

自建 coturn 使用 `use-auth-secret`，将与 `static-auth-secret` 相同的高强度共享密钥填入服务器的 `turn.secret`，至少 16 个字符。将可达的地址填入 `turn.urls`。如需 TLS 443，先确认端口、证书、DNS 和实际中继端口范围已就绪。[coturn 配置说明](https://github.com/coturn/coturn/wiki/turnserver)。

选择「仅中继测试」会将本次联机的新连接设为仅中继。取得中继地址后，再让两位玩家实际加入同一场放映或共听。测试完成可以切回好友直连。地址检测本身不能证明任意两地都能通。

## 大场放映用 MediaMTX

服务器可连接已有的 [WHIP 发布端](https://mediamtx.org/docs/publish/webrtc-clients) 和 [WHEP 读取端](https://mediamtx.org/docs/read/webrtc)。配置 `relay.baseUrl`，不要包含路径名、`/whip` 或 `/whep`。给中转服务用户授权发布和读取 `mq-<场次 UUID>` 形式的临时路径，填 Basic 用户名及密码或 Bearer 令牌。反向代理保留认证头、SDP、会话 Location 和删除请求。媒体服务公布的候选地址要能被观众访问。

`relay.capacity` 允许 9 至 100 人，默认 50。房主在「同屏放映」选服主转播档。房主发一路，观众按需拉取画面和伴音，两条订阅可分别停止。使用转播服务时音画会到该服务。选 720p 时单路预算约 1.6 Mbps，50 位观众全部看画面时转播端需约 80 Mbps 出站，另留协议和峰值余量。人数设置不代表可用带宽。此模式用标准接口，未接入 Cloudflare 专有 SFU 会话 API。

## 可选的游戏通道兜底

默认关闭。按需启用示例中的 `allowInBandAssetRelay`、`allowInBandVoiceRelay`，同时将对应每小时额度设为 1 至 4096 MiB。单曲中转上限 1 至 8 MiB。全服按音乐、语音独立统计上下行及帧开销，额满中止。双方还要在「弱网兜底」中同意。游戏服务器可以读取中转内容。此通道不传视频。

歌曲在发出第一个分片前预扣整首双向流量和分片开销。每位发送者在 20 个服务端 tick 内最多转发 48 个歌曲分片，每片至多 12 KiB。卡顿后集中到达的分片最多暂存 24 个，最多占用 288 KiB 的音频数据内存。下一轮会先核对连接、维度、播放范围和授权，再按原顺序转发并占用当轮额度。超出缓冲上限会取消该次传输。撤回或离线会丢弃未转发分片，服务端不写歌曲到磁盘。话筒不走这个缓冲。

以上服务用本地隔离环境验证。云账户、真实跨网链路和容量需要按具体部署验收。可复现的步骤与验证边界见[联机测试](../verification/stagelink/README.md)。
