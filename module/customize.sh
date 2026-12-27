#!/system/bin/sh
SKIPUNZIP=0
ui_print '自动记账模块 1.0.0-rc61'
[ "$BOOTMODE" = true ] || abort '仅支持Android管理器安装，不支持Recovery'
API_LEVEL=${API:-$(getprop ro.build.version.sdk)}
[ "$API_LEVEL" -ge 34 ] 2>/dev/null || abort '仅支持Android14 / API34及以上（FLAG_NOT_ACCESSIBILITY_TOOL）'
[ ! -L /data/adb/localledger ] || abort '数据目录为符号链接，已拒绝安装'
if [ -d /data/adb/localledger ]; then
  [ "$(readlink -f /data/adb/localledger)" = /data/adb/localledger ] || abort '数据路径不安全'
  [ "$(stat -c %u /data/adb/localledger)" = 0 ] || abort '数据目录不是root所有，已拒绝安装'
fi
ui_print '不安装APK，不改SELinux，不修改无障碍授权，不读取旧App私有账本'
ui_print '首次安装默认停止，请重启后在管理器WebUI点击启用'
ui_print '启用后开机自动启动；停止按钮同时关闭开机启动'
ui_print '旧版APK及账本保留，请先在旧版导出CSV备份并关闭旧版自动记账'
set_perm_recursive "$MODPATH" 0 0 0755 0644
for SCRIPT in control.sh service.sh action.sh uninstall.sh; do
  set_perm "$MODPATH/$SCRIPT" 0 0 0755
done
mkdir -p /data/adb/localledger || abort '无法创建持久数据目录'
chmod 0700 /data/adb/localledger
ui_print '卸载/禁用模块会停止采集；卸载保留 /data/adb/localledger 账本以防丢失'
ui_print '兼容性需实机验收；无法访问的敏感付款页不会绕过限制'
