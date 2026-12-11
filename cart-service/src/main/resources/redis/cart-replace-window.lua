-- 再来一单：把某个窗口的购物车整体替换为本次订单的菜品。
-- 删除旧行、写入新行、容量校验必须发生在同一段脚本里：分开两次调用会留出"车是空的"中间态，
-- 断连时学生就会看到空车；两次调用之间也可能有别的加购被误删。
--
-- 与 cart-mutate.lua 的 clearWindow 相比，这里多做了三件事：
--   1. 写入新行，而不是只删；
--   2. 容量按"删除后剩余行数 + 新增行数"判定，不能用 HLEN 直接比上限；
--   3. 对每一行做 Field/JSON 结构校验，坏数据整批中止，绝不半删半写。
--
-- 参数布局：
--   KEYS[1] 购物车 Hash Key
--   ARGV[1] windowId（正整数字符串）
--   ARGV[2] ttl 毫秒
--   ARGV[3] maxItems 种类上限
--   ARGV[4] maxQuantity 单项数量上限
--   ARGV[5] rowCount 本次写入行数
--   之后每行 7 个参数：productId, selectionKey, quantity, revision, productName, productCode, specificationText
local key = KEYS[1]
local windowId = ARGV[1]
local ttl = tonumber(ARGV[2])
local maxItems = tonumber(ARGV[3])
local maxQuantity = tonumber(ARGV[4])
local rowCount = tonumber(ARGV[5])

local OK = 1
local CAPACITY_EXCEEDED = -2
local QUANTITY_EXCEEDED = -3
local CORRUPT = -4
local DUPLICATE_ROW = -5
local INVALID_ARGUMENT = -6

if windowId == nil or string.match(windowId, '^[1-9][0-9]*$') == nil
        or ttl == nil or maxItems == nil or maxQuantity == nil
        or rowCount == nil or rowCount < 0 then
    return INVALID_ARGUMENT
end

-- 规格键规则与 cart-mutate.lua 完全一致：base 或最多十个升序正整数字符串。
local function validSelectionKey(candidate)
    if candidate == 'base' then
        return true
    end
    if type(candidate) ~= 'string' or string.len(candidate) == 0 or string.len(candidate) > 210
            or string.sub(candidate, 1, 1) == '-' or string.sub(candidate, -1) == '-'
            or string.find(candidate, '--', 1, true) ~= nil then
        return false
    end
    local count = 0
    local previous = nil
    for part in string.gmatch(candidate, '[^-]+') do
        count = count + 1
        if count > 10 or string.match(part, '^[1-9][0-9]*$') == nil then
            return false
        end
        if previous ~= nil and (string.len(previous) > string.len(part)
                or (string.len(previous) == string.len(part) and previous >= part)) then
            return false
        end
        previous = part
    end
    return count > 0
end

-- 无规格必须沿用历史 windowId:productId 格式，与仓储层 field() 保持一致。
local function expectedField(rowProductId, rowSelectionKey)
    local base = windowId .. ':' .. rowProductId
    if rowSelectionKey == 'base' then
        return base
    end
    return base .. ':' .. rowSelectionKey
end

-- 先解析全部行参数，任何一行不合法都整批拒绝，避免只写一部分。
local rows = {}
local seen = {}
local cursor = 6
for index = 1, rowCount do
    local productId = ARGV[cursor]
    local selectionKey = ARGV[cursor + 1]
    local quantityText = ARGV[cursor + 2]
    local revision = ARGV[cursor + 3]
    local productName = ARGV[cursor + 4]
    local productCode = ARGV[cursor + 5]
    local specificationText = ARGV[cursor + 6]
    cursor = cursor + 7

    if productId == nil or string.match(productId, '^[1-9][0-9]*$') == nil
            or not validSelectionKey(selectionKey)
            or revision == nil or string.len(revision) == 0 then
        return INVALID_ARGUMENT
    end
    local quantity = tonumber(quantityText)
    if quantity == nil or quantity < 1 or quantity % 1 ~= 0 then
        return INVALID_ARGUMENT
    end
    -- 数量越界单独返回，调用方据此把该行判为"数量超限"而不是整批参数错误。
    if quantity > maxQuantity then
        return QUANTITY_EXCEEDED
    end
    local field = expectedField(productId, selectionKey)
    if seen[field] then
        return DUPLICATE_ROW
    end
    seen[field] = true
    rows[#rows + 1] = {
        productId = productId, selectionKey = selectionKey, quantity = quantity,
        revision = revision, productName = productName or '', productCode = productCode or '',
        specificationText = specificationText or '', field = field
    }
end

-- 校验目标窗口现有行的完整性：只有结构正确的行才允许被删除，
-- 否则整批中止，避免把损坏数据当正常行清掉。
local prefix = windowId .. ':'
local removable = {}
for _, itemField in ipairs(redis.call('HKEYS', key)) do
    if string.sub(itemField, 1, string.len(prefix)) == prefix then
        local raw = redis.call('HGET', key, itemField)
        local ok, decoded = pcall(cjson.decode, raw)
        -- 与 cart-mutate.lua 的 decodeAndValidate 保持同等强度：数量、勾选状态、版本号都要合法，
        -- 否则宁可整批中止也不要把疑似损坏的行当正常行清掉。
        if not ok or type(decoded) ~= 'table'
                or type(decoded.quantity) ~= 'number' or decoded.quantity < 1 or decoded.quantity % 1 ~= 0
                or type(decoded.checked) ~= 'boolean'
                or type(decoded.revision) ~= 'string' or string.len(decoded.revision) == 0
                or tostring(decoded.windowId) ~= windowId
                or type(decoded.productId) ~= 'string' then
            return CORRUPT
        end
        local storedSelectionKey = decoded.selectionKey
        if storedSelectionKey == nil or storedSelectionKey == cjson.null then
            storedSelectionKey = 'base'
        end
        if not validSelectionKey(storedSelectionKey)
                or itemField ~= expectedField(decoded.productId, storedSelectionKey) then
            return CORRUPT
        end
        removable[#removable + 1] = itemField
    end
end

-- 容量按"现有总行数 - 将删除行数 + 新增行数"判定。HLEN 统计的是所有窗口，
-- 直接用 HLEN 比上限会把别的窗口的菜算进来，导致误判种类已满。
local remaining = redis.call('HLEN', key) - #removable + #rows
if remaining > maxItems then
    return CAPACITY_EXCEEDED
end

-- 到这里才开始写：先删本窗口旧行，再写入新行，两者之间不存在可见的空车状态。
for _, itemField in ipairs(removable) do
    redis.call('HDEL', key, itemField)
end
for _, row in ipairs(rows) do
    redis.call('HSET', key, row.field, cjson.encode({
        windowId = windowId,
        productId = row.productId,
        selectionKey = row.selectionKey,
        quantity = row.quantity,
        checked = true,
        revision = row.revision,
        productNameSnapshot = row.productName,
        productCodeSnapshot = row.productCode,
        specificationTextSnapshot = row.specificationText
    }))
end
if redis.call('EXISTS', key) == 1 then
    redis.call('PEXPIRE', key, ttl)
end
return OK
