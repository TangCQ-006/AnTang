# 安糖 · 血糖记录 API

一个使用 Java 17、Spring Boot 和 H2 的血糖记录服务。用户注册后，可以在自己的账户下记录、查询和删除血糖数据，也可以查看指定天数内的基础统计。

## 本地运行

```bash
mvn verify
java -jar target/antang-0.1.0-SNAPSHOT.jar
```

服务默认在 `127.0.0.1:8080` 监听，数据保存在 `data/`。使用 `PORT` 环境变量可指定其他端口。

## API

| 方法和路径 | 用途 |
| --- | --- |
| `POST /api/v1/accounts` | 注册并返回会话令牌 |
| `POST /api/v1/accounts/sessions` | 登录并返回会话令牌 |
| `DELETE /api/v1/accounts/sessions/current` | 退出当前会话 |
| `POST /api/v1/glucose-readings` | 新增一笔血糖记录 |
| `GET /api/v1/glucose-readings?days=14` | 查询最近 200 笔匹配记录 |
| `GET /api/v1/glucose-readings/summary?days=7` | 查看窗口内全部记录的数量、平均值、最小值和最大值 |
| `DELETE /api/v1/glucose-readings/{id}` | 删除自己的指定记录 |

注册和登录接收 `username`、`password`；令牌通过 `Authorization: Bearer <access_token>` 请求头传给其余接口。会话有效期为七天。用户名使用 3 至 32 位 ASCII 字母、数字或下划线，密码长度为 10 至 128 个字符。

血糖值字段为 `value_mg_dl`，测量时间 `measured_at` 使用带时区的 ISO 8601 格式。可选备注字段为 `note`。查询天数范围为 1 至 90 天。

```json
{
  "value_mg_dl": 105,
  "measured_at": "2026-01-01T08:30:00+08:00",
  "note": "早餐前"
}
```
