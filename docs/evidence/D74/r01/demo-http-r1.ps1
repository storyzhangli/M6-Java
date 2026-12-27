# =====================================================================
# D74 Workflow v6 六阶段演示脚本（R1 / 2026-12-27）
# 前置：jar 已打包；ACCESS_ENABLED=true 起 boot；one_auth_principal 已 seed
#       三枚 DEMO-D74-R1-* 凭据（见同目录 seed-principal-r1.sql，跑完删）。
# 用法：powershell -File demo-http-r1.ps1  （转录自动落本目录 boot-demo-http-transcript.txt）
# 链路：问设备故障 → 检索证据 → 查询设备/建草稿 → 人工审批 → 完成/驳回
# 口径：身份全部由 Bearer 凭据宿主侧绑定，请求体不携带任何身份字段。
# =====================================================================
$ErrorActionPreference = 'Continue'
$base  = 'http://127.0.0.1:8080/api/v1/workflow'
$hdrU  = @{ Authorization = 'Bearer d74r1-demo-user-token-20261227' }
$hdrA  = @{ Authorization = 'Bearer d74r1-demo-admin-token-20261227' }
$out   = Join-Path $PSScriptRoot 'boot-demo-http-transcript.txt'
$lines = New-Object System.Collections.Generic.List[string]
function Log($s) { $lines.Add($s); Write-Host $s }
function Post($url, $headers, $body) {
    try {
        $r = Invoke-WebRequest -Uri $url -Method POST -Headers $headers `
             -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body)) `
             -UseBasicParsing -TimeoutSec 30
        return @{ code = [int]$r.StatusCode; json = ($r.Content | ConvertFrom-Json) }
    } catch {
        return @{ code = -1; json = $null; err = $_.Exception.Message }
    }
}

$issueBody = @'
{"workflowRunId":"","deviceSerial":"DEV-X9-001","deviceModel":"X9",
 "rawFaultCode":"E-42","symptomText":"设备冒烟并触发安全联锁告警",
 "requestKey":"DEMO-D74-R1-S2","suggestedCategory":"SAFETY","suggestedQuery":"安全联锁 冒烟 E-42"}
'@

'==== S1 问设备故障·未认证拒绝（身份层在业务前） ===='
$neg = Post "$base/device-issue" @{} $issueBody
Log ("S1 HTTP=" + $neg.code + " code=" + $neg.json.code + " msg=" + $neg.json.msg)

'==== S2 问设备故障→检索证据→查询设备→创建草稿（USER Bearer） ===='
$s2 = Post "$base/device-issue" $hdrU $issueBody
Log ("S2 HTTP=" + $s2.code + " status=" + $s2.json.data.status +
     " runId=" + $s2.json.data.workflowRunId + " engineInstance=" + $s2.json.data.engineInstance)
$runId  = $s2.json.data.workflowRunId
$engId  = $s2.json.data.engineInstance
Log ("S2 节点账=" + ($s2.json.data.nodeRows | ForEach-Object { $_.node + ':' + $_.outcome }) -join ' | ')

'==== S3 越权审批：USER 自批必须被拒（requiredRole=ADMIN） ===='
$apprBody = '{"engineInstanceId":"' + $engId + '","draftId":"SEE-S5","action":"APPROVE"}'
# 草稿 id 从库取，演示口径先拒后批，S3 用占位 draft 也应先过角色闸
$s3 = Post "$base/approval" $hdrU ('{"engineInstanceId":"' + $engId + '","draftId":"x","action":"APPROVE"}')
Log ("S3 HTTP=" + $s3.code + " code=" + $s3.json.code + " msg=" + $s3.json.msg)

'==== S4 重复执行：同 requestKey 重投幂等复用（不产生第二张草稿） ===='
$s4 = Post "$base/device-issue" $hdrU $issueBody
Log ("S4 HTTP=" + $s4.code + " status=" + $s4.json.data.status + " runId 复用=" + ($s4.json.data.workflowRunId -eq $runId))

'==== S5 人工审批：ADMIN Bearer 批准 → 完成 ===='
& "E:\SoftwareInstall\CyberSecurity\Mysql\mysql-commercial-9.7.0-winx64\bin\mysql.exe" --host=127.0.0.1 --user=root --password=123456 --database=ai_db -e "SELECT draft_id FROM one_ticket_draft WHERE draft_key='DEMO-D74-R1-S2'" 2>$null | Select-Object -Skip 1 | ForEach-Object { $draftId = $_.Trim() }
Log ("S5 draftId=" + $draftId)
$s5 = Post "$base/approval" $hdrA ('{"engineInstanceId":"' + $engId + '","draftId":"' + $draftId + '","action":"APPROVE"}')
Log ("S5 HTTP=" + $s5.code + " status=" + $s5.json.data.status)

'==== S6 链态回查（trace 端点 + DB 三层对账见脚本尾） ===='
$t = Invoke-WebRequest -Uri "$base/trace/$runId" -Headers $hdrA -UseBasicParsing -TimeoutSec 20
$tr = $t.Content | ConvertFrom-Json
Log ("S6 trace status=" + $tr.data.status + " terminal=" + $tr.data.terminal)

'==== S7 越权设备：DEV-OTHER-999 不在 USER 可见域 → 链在鉴权节点拒 ===='
$s7 = Post "$base/device-issue" $hdrU ($issueBody -replace 'DEV-X9-001','DEV-OTHER-999' -replace 'DEMO-D74-R1-S2','DEMO-D74-R1-S7')
Log ("S7 HTTP=" + $s7.code + " status=" + $s7.json.data.status + " code=" + $s7.json.code)

'==== S8 驳回臂：新建链后 ADMIN REJECT ===='
$s8 = Post "$base/device-issue" $hdrU ($issueBody -replace 'DEMO-D74-R1-S2','DEMO-D74-R1-S8')
$eng8 = $s8.json.data.engineInstance
& "E:\SoftwareInstall\CyberSecurity\Mysql\mysql-commercial-9.7.0-winx64\bin\mysql.exe" --host=127.0.0.1 --user=root --password=123456 --database=ai_db -e "SELECT draft_id FROM one_ticket_draft WHERE draft_key='DEMO-D74-R1-S8'" 2>$null | Select-Object -Skip 1 | ForEach-Object { $draft8 = $_.Trim() }
$s8b = Post "$base/approval" $hdrA ('{"engineInstanceId":"' + $eng8 + '","draftId":"' + $draft8 + '","action":"REJECT"}')
Log ("S8 issue=" + $s8.json.data.status + " -> reject=" + $s8b.json.data.status)

'==== 状态对账（链态/草稿表/审计表 三层） ===='
& "E:\SoftwareInstall\CyberSecurity\Mysql\mysql-commercial-9.7.0-winx64\bin\mysql.exe" --host=127.0.0.1 --user=root --password=123456 --database=ai_db -e "SELECT draft_key,draft_status,user_id FROM one_ticket_draft WHERE draft_key LIKE 'DEMO-D74-R1%'; SELECT action,from_status,to_status,result FROM one_ticket_approval_audit WHERE draft_key LIKE 'DEMO-D74-R1%'" 2>$null | ForEach-Object { Log $_ }

[IO.File]::WriteAllLines($out, $lines, (New-Object System.Text.UTF8Encoding($false)))
"transcript -> $out"
