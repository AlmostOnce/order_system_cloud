"""静态检查文件服务的业务类型与角色配置是否与代码一致。

只读源码与配置，不编译 Java、不连数据库、不启动服务。用途是提前发现两类只能靠人工
自觉的问题：

1. 业务服务用了新的 bizType，但 file-service 的 ``file.biz-types`` 没有登记。
   阶段 2 起未登记的业务类型一律拒绝，漏一条就是整条上传链路 400。
2. ``file.upload-roles`` 里写了不存在的角色编码。
   角色比较忽略大小写但要求编码存在，写错等于该角色永远传不了文档。
"""
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / 'file-service/src/main/resources/application.yml'
ROLE_CODE = ROOT / 'common-core/src/main/java/com/hbue/ordering/common/core/role/RoleCode.java'

# 调用方声明 bizType 的方法；出现这些调用才在语句内找大写字符串。
CALL_HINT = re.compile(r'\b(?:requireFileKey|requireImageKey|resolveUpdateKey|upload)\s*\(')

# 以常量形式声明的 bizType，如 private static final String SUPPORT_IMAGE_BIZ_TYPE = "SUPPORT_IMAGE"。
BIZ_CONST = re.compile(r'\b[A-Z0-9_]*BIZ_TYPE[A-Z0-9_]*\s*=\s*"([A-Z][A-Z0-9_]{2,})"')

# 大写字符串只有落到这些形态才视为 bizType 候选，避免把角色编码、错误码当成业务类型。
BIZ_SHAPE = re.compile(r'^(?:[A-Z][A-Z0-9_]*_(?:IMAGE|ATTACHMENT|FILE|DOCUMENT|AVATAR|DOC)|OTHER)$')


def read(path):
    return path.read_text(encoding='utf-8-sig')


def parse_section(lines, section, value_pattern):
    """解析 ``file:`` 下某个两段式配置块，返回 ``{键: 值}``。"""
    values = {}
    inside = False
    for line in lines:
        if re.match(r'^  ' + section + r':\s*$', line):
            inside = True
            continue
        if not inside:
            continue
        # 缩进回退到两段以内说明当前块结束。
        if line.strip() and not line.startswith('    '):
            break
        match = re.match(value_pattern, line)
        if match:
            value = match.group(2) if match.lastindex and match.lastindex >= 2 else ''
            values[match.group(1)] = value
    return values


def main():
    lines = read(CONFIG).splitlines()
    biz_types = parse_section(lines, 'biz-types', r'^    ([A-Z][A-Z0-9_]*):\s*([A-Za-z][A-Za-z0-9]*)\s*$')
    upload_roles = parse_section(lines, 'upload-roles', r'^    ([A-Z][A-Z0-9_]*):\s*\[(.*)\]\s*$')
    groups = parse_section(lines, 'groups', r'^    ([A-Z][A-Z0-9_]*):\s*$')

    assert biz_types, '未解析到 file.biz-types，配置格式可能已变更'
    assert groups, '未解析到 file.groups，配置格式可能已变更'

    # 业务类型必须指向已定义的类型组，否则启动校验会失败。
    for biz_type, group in biz_types.items():
        assert group in groups, f'业务类型 {biz_type} 指向未定义的组 {group}'

    used = set()
    for java in ROOT.glob('*/src/main/java/**/*.java'):
        text = read(java)
        # 常量形式也要过形态过滤：站内通知同样用 ``BIZ_TYPE_*`` 命名（COMMENT/COUPON/PAYMENT），
        # 那是消息业务类型，不是文件业务类型，混进来会产生大量假缺陷。
        for literal in BIZ_CONST.findall(text):
            if BIZ_SHAPE.match(literal):
                used.add(literal)
        for statement in text.split(';'):
            if not CALL_HINT.search(statement):
                continue
            for literal in re.findall(r'"([A-Z][A-Z0-9_]{2,})"', statement):
                if BIZ_SHAPE.match(literal):
                    used.add(literal)

    missing = sorted(used - set(biz_types))
    if missing:
        print('以下业务类型在代码中使用但未在 file.biz-types 登记，上传会被直接拒绝：')
        for item in missing:
            print('  - ' + item)
        return 1

    roles = set(re.findall(r'^\s{4}([A-Z_]+)\("', read(ROLE_CODE), re.M))
    assert roles, '未解析到 RoleCode 枚举常量'
    configured_roles = set()
    for group, raw in upload_roles.items():
        assert group in groups, f'upload-roles 引用了未定义的组 {group}'
        for role in (item.strip() for item in raw.split(',')):
            if not role:
                continue
            configured_roles.add(role)
            assert role in roles, f'upload-roles.{group} 含不存在的角色编码 {role}'

    unused = sorted(set(biz_types) - used)
    print('文件策略静态检查通过：')
    print('  类型组        = ' + ', '.join(sorted(groups)))
    print('  已登记业务类型 = ' + ', '.join(sorted(biz_types)))
    print('  代码实际使用   = ' + ', '.join(sorted(used)))
    print('  上传角色限制   = ' + (', '.join(sorted(configured_roles)) if configured_roles else '无'))
    if unused:
        print('  仅登记未使用   = ' + ', '.join(unused) + '（如无对应业务，可从配置移除）')
    return 0


if __name__ == '__main__':
    sys.exit(main())
