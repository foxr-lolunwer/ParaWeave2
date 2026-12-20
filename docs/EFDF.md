# EFDF 语法参考

本文以 ParaWeaveEngine 2.21.3 为准。EFDF 用同一种语法编写 PDX 数据、HOI4 本地化、模板和局部覆盖。

## 功能概览

| 功能 | 相关语法 |
| --- | --- |
| 表达 PDX 数据和同名成员 | `=`、`+=`、虚拟键 `%`、圆括号数组 `()`、方括号数组 `[]`、`&bare` |
| 定义、复用与批量生成 | `&define`、`&use`、`&export`、`&import`、`&repeat`、定义引用 `@`、参数引用 `${…}` |
| 局部覆盖和跨文件对象复用 | `&modifier_file`、路径别名 `!{…}`、`: existing`、`&get_object`、`&get_object_all` |
| 成员筛选与数组去重 | `&replace`、`&delete`、`&delete_all`、`&keep`、`&keep_all`、`&unique` |
| 对象排序 | `&before`、`&after`、`&position` |
| 本地化与产物命名 | `&loc`、`&output_name` |

引擎提供单文件提升、单文件编译和多文件编译，局部覆盖也通过编译入口处理。JetBrains 插件提供文件管理、编辑辅助、引用索引、诊断、提升及编译预览。

## 术语

成员（Member）是对象内的数据条目。具名成员采用 `完整键 运算符 值` 的结构，并按值类型区分为属性、对象成员和数组成员。

| 写法 | 术语 | 英文 |
| --- | --- | --- |
| `x = y` | 属性（标量成员） | Scalar Member |
| `x = { … }` | 对象成员 | Object Member |
| `x = (…)` 或 `x = […]` | 数组成员 | Array Member |
| `y`、`123`、`"text"` | 标量值 | Scalar Value |
| `{ … }` | 对象值 | Object Value |
| `(a b c)` 或 `[a b c]` | 数组值 | Array Value |
| 数组内的 `a`、`b`、`c` | 数组元素 | Array Element |
| 文件最外层的对象 | 根对象 | Root Object |
| 无键的内部对象 | 匿名对象 | Anonymous Object |
| 无赋值的裸条目 | 裸成员 | Bare Member |

对象成员可简称对象，其内部的直接对象成员可称为子对象。根对象的花括号可以省略。

以 `iconType%experience_bg = { … }` 为例，`iconType` 是键名（Key Name），`experience_bg` 是虚拟后缀（Virtual Suffix），`iconType%experience_bg` 是完整键（Complete Key），`=` 是运算符（Operator）。带虚拟后缀的完整键称虚拟键。用 `::` 连接完整键形成成员路径，例如 `guiTypes::containerWindowType%main::width`。指向对象成员的路径可称对象路径。ID 用于具体业务标识。

| 写法 | 术语 |
| --- | --- |
| `&repeat`、`&define`、`&get_object`、`&get_object_all` | 指令 |
| `&modifier_file`、`&loc`、`&output_name` | 头指令 |
| `: existing` | 成员修饰符 |
| `${index}` | 参数引用 |
| `@build` | 定义引用 |
| `@fleet::build` | 限定定义引用 |
| `!{vanilla}` | 路径别名引用 |

## 文件类型

| 文件名示例 | 用途 |
| --- | --- |
| `fleet.txt.efdf`、`main.gui.efdf`、`models.gfx.efdf` | 编译成 PDX。默认产物名去掉最后的 `.efdf`。 |
| `fleet.yml.efdf` | 编译成 HOI4 本地化 YML。用 `&loc` 指定语言。 |
| `fleet.ref.efdf` | 引用文件，导出供数据文件调用的定义。 |
| `local.paths.efdf` | 路径表，维护别称与本机绝对目录的对应关系。 |
| `fleet.mod.efdf` | 模组信息清单。各成员及写法见 [模组信息模板](../xxx.mod.efdf)。 |

引用文件和两类配置文件各自作为编译输入或元数据使用。它们本身没有 PDX 产物。模组清单用于记录信息，编译器只读取显式传入的路径表与引用文件来解析相应引用。

## 文件头与头指令

头指令 `&loc`、`&output_name` 和 `&modifier_file` 集中写在文件开头，彼此顺序自由，前面和中间可以有空行或注释。根对象用花括号包裹时，把头指令写在根对象的左花括号内侧。所有 `&import`、`&define` 和正文成员都写在文件头之后。

JetBrains 插件只用文件头确定项目树里的产物折叠关系。正文里还没写完的指令或定义会由编辑器和编译器照常诊断。

## HOI4 本地化和输出命名

`.yml.efdf` 用 EFDF 的 `键 = "文本"` 写本地化。语言由文件头的 `&loc` 指定，源文件名省略 `_l_语言`。例如，将下面的内容保存为 `frontier.yml.efdf`：

~~~efdf
&loc = "simp_chinese"
&output_name = "flte_frontier"

FLTE_TITLE = "前沿科技"
&repeat = {
    items = [{ id = naval label = "海军" }]
    template = { FLTE_${id}_TITLE = ${label} }
}
~~~

默认名称是 `frontier_l_simp_chinese.yml`。示例指定了 `&output_name`，产物为 `flte_frontier_l_simp_chinese.yml`，语言头是 `l_simp_chinese:`，编码为带 BOM 的 UTF-8。这个文件类型的输入语法仍是 EFDF，产物格式限于 HOI4 本地化 YML。

现有 EFDF 指令可用于展开和筛选，模板的中间数据可以是对象或数组。最终产物只接受顶层的 `键 = "文本"` 条目。若移除虚拟后缀后得到两个同名条目，编译报错。

选中 HOI4 本地化 `.yml` 文件后，用 JetBrains 插件的 **Lift File** 可以在同目录生成 `.yml.efdf`。也可以运行 `paraweave lift fleet_l_simp_chinese.yml -o fleet.yml.efdf`。提升从 `l_simp_chinese:` 读取语言，生成 `&loc = "simp_chinese"`，并省略文件名中匹配的语言后缀。引擎接受 `KEY: "文字"` 和 `KEY:0 "文字"`，提升时保留注释而省略可选的版本数字。一个输入文件使用一个语言头。

`&output_name` 也可用于普通 EFDF，放在文件头，值只写基本名。值不能为空或全为空白，也不能包含句点、目录分隔符、控制字符或文件名非法字符。基本名不得以空白开头。有扩展名的产物允许基本名末尾保留空格，无扩展名的产物不得以空白结尾。扩展名继续由源文件类型决定，例如 `main.gui.efdf` 加上 `&output_name = "fleet_ui"` 后生成 `fleet_ui.gui`，`&output_name = "RAJ_GOE_organization "` 用于 `.txt.efdf` 时生成 `RAJ_GOE_organization .txt`。命令行单文件的显式 `-o` 可以指定完整目标路径，批量编译的 `-o` 指定产物目录。

## 对象、值和注释

文件使用 UTF-8，可带 BOM。根对象可以省略最外层花括号。具名成员写成 `完整键 运算符 值`。对象中的成员与普通数组元素用空白分隔，空格和换行等价。`#` 到行尾是注释。编辑器支持把成对的 `#region` 和 `#endregion` 用作折叠区域。

成员、指令和命名参数统一用 `=` 赋值，例如 `speed = 15`、`&use = @entry(id = scout)` 和 `&export = "fleet_templates"`。数组追加使用 `+=`，成员路径和限定定义引用使用 `::`。

~~~efdf
# 舰队设置
fleet = {
    id = fleet_1
    enabled = yes
    speed = 12.5
    position = { x = 20 y = 30 }
}
~~~

| 写法 | 含义 |
| --- | --- |
| `fleet_1`、`yes`、`12.5`、`100%` | 裸值，按原样写入 PDX。用 PDX 所需的 `yes` 或 `no` 表达布尔值。 |
| `"Main fleet"` | 带双引号的字符串。双引号也用于包含空格等字符的键。 |
| `'@ship_speed'` | 将一个单独的 PDX 裸词写成字面值，输出 `@ship_speed`。 |
| `{ x = 20 y = 30 }` | 对象。 |
| `(1 2)` | 圆括号数组，输出 PDX 的 `{ 1 2 }`。 |
| `["One" "Two"]` | 方括号数组，输出 PDX 的 `["One" "Two"]`。 |
| `()`、`[]`、`{}` | 分别为空圆括号数组、空方括号数组和空对象。 |

两种数组都可包含对象、其他数组和表达式。引号内支持 `\\`、`\"`、`\'`、`\/`、`\n`、`\r`、`\t`、`\b`、`\f` 和四位十六进制的 `\uXXXX`。普通字符串中的 `${名称}` 和 `!{别称}` 是字面文本。格式字符串和底稿路径的展开规则见下文。

提升原版 PDX 时，`[]` 数组直接提升为 EFDF 的 `[]`，包括空数组和嵌套数组。原版文件直接作为覆盖底稿时，也按方括号数组处理。

## 赋值、追加和虚拟键

### 重复键判定

在同一个对象中，解析后的键名和虚拟后缀都相同就视为重复键。不同运算符共用同一个键的位置。例如 `year > 1936` 后接 `year < 1940`，最终只输出 `year < 1940`。分别使用 `year%start` 和 `year%end` 可以保留两条比较。更新已有键时保留原位置，新键默认追加到对象末尾。

虚拟键写作 `键名%后缀`，`%` 两侧紧贴。它让具有同一个 PDX 输出名的成员保留各自的编译身份。静态裸后缀可以是 ASCII 标识符或纯数字。后缀也可以写成双引号字符串。把整个键写成引号字符串时，其中的 `%` 是键名的一部分。

### 运算符

`=` 遇到两个对象时递归合并，数组和标量由后一次写入覆盖。每次 `+=` 都按展开顺序向同一个完整键追加同类型数组，保留重复元素。目标尚未定义时从空数组开始。`>`、`<`、`>=`、`<=` 和 `!=` 接收标量，并保留为 PDX 比较操作符。

~~~efdf
modifier%attack = { factor = 1.2 enabled = yes }
modifier%defense = { factor = 1.1 }
modifier%attack = { factor = 1.3 }
equipment = (destroyer)
equipment += (cruiser)
year%start >= 1939
year%end < 1946
~~~

输出保留两个 `modifier`。`attack` 的 `factor` 为 `1.3`，并保留 `enabled`。两个 `year` 比较也各自保留，所有虚拟后缀都在输出时去掉。

## 定义、引用和参数

`&define` 在当前对象内定义常量或模板。有形参的定义要写签名。零参数定义可写 `name = 值` 或 `name() = 值`。定义在该对象及其子对象可见，同一作用域内的名字必须唯一。内层定义按名字遮蔽外层，调用只校验选中定义的签名。宏在定义处的作用域查找其他定义。

- `name(id, cost = 8, roles = []) = 值` 声明一个必填参数 `id` 和两个有默认值的参数 `cost`、`roles`。签名里的参数以逗号分隔，可写尾逗号。默认值可以是标量、字面数组或字面对象，也可以为空数组或空对象。定义体中的 `${参数名}` 引用该值，默认值统一写在签名中。
- `@name(scout, cost = 8)` 先按签名顺序绑定位置实参，再按名字绑定命名实参。命名实参可以调整顺序。调用括号紧跟宏名，实参用逗号分隔，可写尾逗号。位置实参超出签名长度、出现在命名实参后、缺少必填参数、传入未知参数或重复绑定同一形参时，编译报错。
- 只在省略实参时使用默认值，显式传入的空数组、空对象或空字符串均有效。没有实参时也可写 `@name`。用命名实参可以跳过前面使用默认值的形参，例如 `@build_entry(scout, roles = (patrol))`。形参顺序会影响已有的位置调用。
- 宏只接收本次调用的实参与签名默认值。调用另一个宏时，用 `@other(id = ${id})` 显式传递变量。`&repeat` 的 `template` 调用宏时遵循相同规则。
- 独立的 `${name}` 保留标量、数组或对象的值类型和引号属性。嵌在裸键、虚拟后缀、裸值或格式字符串中时，参数必须是标量。`f"…"` 输出带引号的字符串，`f'…'` 输出裸词。格式串中用 `$$` 表示字面的 `$`。
- 宏名和形参名使用 ASCII 字母、数字和下划线，第一个字符为字母或下划线。插值后的键名和虚拟后缀分别作为完整文本使用。`&define` 之外的参数位置仍可写局部默认值，如独立的 `${rows = []}`。

~~~efdf
&define = {
    default_speed = 15
    build_entry(id, cost = 8, roles = (escort patrol)) = {
        ${id}_entry = {
            label = f"Ship ${id}"
            cost = ${cost}
            roles = ${roles}
            speed = @default_speed
        }
    }
}
&use = @build_entry(scout, roles = (patrol))
~~~

`@name` 读取本文件作用域内的定义，`@文件标识::name` 读取显式导入的定义。`&use` 把对象或对象数组展开到当前对象。把宏调用写在普通成员右侧时，求值结果作为该成员的值。

### 引用文件

引用文件根部写一个 `&export` 和所需的 `&define`。`&export` 指定引用标识，数据文件通过根级的 `&import` 声明要使用的标识，并在编译时显式传入引用文件。引用标识可以是 ASCII 字母、数字和下划线组成的标识符，第一个字符为字母或下划线。同一次编译的引用标识唯一。

`fleet.ref.efdf` 导出以下定义。

~~~efdf
&export = "fleet_templates"
&define = { default_speed() = 15 }
~~~

`fleet.txt.efdf` 使用限定引用。

~~~efdf
&import = ["fleet_templates"]
fleet = { speed = @fleet_templates::default_speed }
~~~

## 批量生成

`&repeat` 的 `items` 接收对象数组，空数组执行零次。`default` 提供可选的默认参数，`template` 提供要展开的对象、对象数组或宏。每组参数先继承外层参数，再应用 `default` 和当前数据项。模板中的 `index` 由当前循环绑定为数据项从 0 开始的位置，嵌套循环单独计数。可用 `%${index}` 保留各轮的独立成员，也可用 `+=` 将各轮的元素依次加入同一数组。

~~~efdf
fleet = {
    &repeat = {
        items = [
            { id = scout }
            { id = escort speed = 19 }
        ]
        default = { speed = 12 }
        template = {
            ship%${id} = { name = f"${id}" speed = ${speed} }
        }
    }
}
~~~

这个例子依次生成 `scout` 和 `escort`。`template` 直接写成数组时，编译器对数组里的每项模板依次遍历全部 `items`。

每轮展开仍按完整键递归合并对象。要生成多个同级 `folder_tabs`，给模板里的 `folder_tabs` 本身写 `folder_tabs%${index}` 或使用唯一的业务标识作后缀。只给内层按钮写虚拟键时，外层 `folder_tabs` 会合并，按钮会保留在同一个对象中。

编辑器会检查 `template` 中直接展开的顶层对象是否在完整键中引用变量，包括对象数组模板。键名 `effect_flte_award_${field}_tech_points` 和虚拟后缀 `folder_tabs%${index}` 都可以提供动态身份。固定键如 `folder_tabs` 或 `folder_tabs%fixed` 会触发弱警告。如果要给同一个 `folder_tabs` 批量添加按钮，推荐把 `&repeat` 写在 `folder_tabs` 内部。存在弱警告时仍可按现有合并规则编译。

省略 `modifiers` 时，下面的循环使用空数组。传入 `modifiers = [{ block = { factor = 2 } } { block = { factor = 3 } }]` 时，两轮生成的虚拟键分别为 `modifier%0` 和 `modifier%1`。

~~~efdf
&define = {
    build_modifiers(modifiers = []) = {
        &repeat = {
            items = ${modifiers}
            template = { modifier%${index} = ${block} }
        }
    }
}
&use = @build_modifiers
~~~

## 删除、保留、数组去重、重置和裸条目

| 写法 | 效果 |
| --- | --- |
| `field = &delete` | 将同一完整键的成员标记为删除。后一次赋值可以用新值重建该成员。 |
| `&delete = [field button%old]` | 在生成和合并完成后，删除当前对象中匹配完整键的成员。 |
| `&delete_all = [path]` | 在生成和合并完成后，删除当前对象中键名为 `path` 的所有成员。 |
| `&keep = [folder path%3]` | 在生成和合并完成后，将指定完整键加入当前对象的保留名单。 |
| `&keep_all = [path]` | 将当前对象中键名为 `path` 的所有成员加入保留名单。 |
| `&unique = [categories names%0]` | 在输出时按完整键对当前对象中的指定标量数组去重。 |
| `&replace = true` | 清空当前对象到这一位置为止已积累的成员以及删除、保留和去重清单。模板展开时，重置作用于该模板自己的对象。 |
| `unit = &bare` | 输出无赋值的裸条目 `unit`。 |
| `&bare = { x = 1 }` | 向当前对象输出一个匿名块。 |

指令使用 `=` 赋值。`&import`、`&delete`、`&delete_all`、`&keep`、`&keep_all` 和 `&unique` 的方括号清单允许用空白或逗号分隔，也可写尾逗号。数组值的元素用空白分隔。

### 按键名删除

`&delete = [path%3]` 精确删除指定完整键。`&delete_all = [path]` 只匹配解析后的键名，会删除当前对象下的 `path`、`path%3` 和 `path%custom` 等成员。清单中只写键名，带虚拟后缀的 `&delete_all = [path%3]` 会报错。匹配范围是当前对象的直接成员，`path_cost` 和子对象中的 `path` 会保留。缺少匹配项时跳过。

~~~efdf
TECH_ban_tech = {
    &delete = [folder%old]
    &delete_all = [path]
}
~~~

两条删除指令都可以放进宏，也都作用于底稿和后续展开生成的成员。`&replace = true` 会清空当前对象已收集的删除清单。`delete = [...]` 是数组成员，删除指令要带 `&`。

### 保留成员

`&keep` 按完整键匹配，`&keep_all` 按解析后的键名匹配，后者的清单只写键名。两种指令可以各写多次，成员只要匹配任意一份保留名单就会被选中。筛选在模板展开和对象合并后作用于当前对象的直接具名成员，保留原有顺序。选中的子对象仍应用它自己内部的指令。匿名条目照常输出。

~~~efdf
technology = {
    folder = { name = infantry }
    start_year = 1936
    path%1 = { leads_to_tech = first }
    path%3 = { leads_to_tech = third }
    path%custom = { leads_to_tech = custom }
    research_cost = 1
    &keep = [folder start_year]
    &keep_all = [path]
    &delete = [path%3]
}
~~~

输出保留 `folder`、`start_year` 和两条 `path`（`path%1`、`path%custom`）。删除优先，`path%3` 即使满足保留条件也会被移除。对象只给出空保留名单时，如 `&keep = []`，其具名成员全部被筛掉。被筛掉的成员无法用作 `&before` 或 `&after` 的锚点。

### 数组去重

`&unique` 在模板展开、对象合并和数组追加完成后执行。`[]` 和 `()` 都保留各元素首次出现的顺序以及原有的括号类型。判重使用元素编译后的文本及是否带引号。因此 `naval` 与 `'naval'` 视为同一项，`"naval"` 则单独保留。

目标缺失或已被删除时跳过。目标值为非数组，或者数组包含对象或嵌套数组时，编译器会报告类型错误。不同虚拟后缀指向各自的数组。

~~~efdf
categories = (TC_BASE TC_NAVAL)
categories += (TC_NAVAL TC_AIR)
&unique = [categories]
~~~

这段代码输出 `categories = { TC_BASE TC_NAVAL TC_AIR }`。

## 局部覆盖和路径别称

在数据文件根部、普通成员和生成指令前放置一条 `&modifier_file`。覆盖使用同一套赋值、合并、追加和删除语义。原生 PDX 底稿先提升，EFDF 底稿直接求值。同一次批量编译会复用同一路径的原生底稿提升结果。

路径写成引号字符串，可使用绝对路径或相对路径。相对路径从声明它的 EFDF 所在目录解析。需要在不同机器上共享覆盖代码时，可以把本机路径写入独立的 `local.paths.efdf`。

~~~efdf
vanilla = "E:/SteamLibrary/steamapps/common/Hearts of Iron IV"
fleet_base = "D:/Mods/FleetBase"
~~~

路径表的每个键都是唯一别称，值为双引号包裹的绝对目录。`&modifier_file` 与 `&get_object`、`&get_object_all` 的 `file` 成员共用 `!{别称}` 展开规则，同一字符串中可以写多个别称。展开值末尾没有 `/`，分隔符在路径字符串里显式写出。编译器按展开后的完整字符串解析路径，未知的别称会报错。

下面的 `position.gui.efdf` 覆盖底稿中 `main_window` 容器下的 `close_button` 按钮坐标。

~~~efdf
&modifier_file = "!{vanilla}/interface/main.gui"

guiTypes = {
    containerWindowType%main_window: existing = {
        buttonType%close_button: existing = { position = { x = 240 } }
    }
}
~~~

### 要求底稿中已有成员

带 `&modifier_file` 的文件可以在成员完整键后写 `: existing`，冒号后留空格。编译器只在直接底稿的对应父对象下匹配完整键，虚拟后缀也必须一致。目标不存在或存在歧义时，编译报错并显示从文件根开始的完整路径，例如 `guiTypes::containerWindowType%main_window::buttonType%close_button`。

命中后按常规运算符规则处理。目标可以是对象、标量、数组或裸成员，`=` 可以修改值类型，`+=` 按现有数组类型规则追加。用 `= &delete` 删除指定成员，也可以在对象内部使用 `&replace = true` 重写内容，存在性检查先于块内重置。同一覆盖文件新增的成员不能作为底稿目标。若 `&replace = true` 已清空目标所在对象，或 `= &delete` 已删除目标或其父级，后续标记导致的缺失错误会指出对应指令及完整目标路径。

~~~efdf
guiTypes = {
    containerWindowType%main_window = {
        iconType%experience_bg: existing = &delete
        width: existing = 300
        categories: existing += (infantry)
    }
}
~~~

父级可以使用普通 `=`。上例的 `guiTypes` 和 `containerWindowType%main_window` 按正常规则合并，三个带 `: existing` 的成员分别检查底稿完整路径。路径中的所有父级必须是底稿中已有的对象。父级缺失或无法进入时，带标记的子成员会报错，诊断含完整路径。

### 核对底稿的完整键

覆盖按提升后的完整键匹配。提升时，同一父对象中的重复键会得到虚拟后缀。唯一的 `name` 值直接用作后缀。同键同名的成员按出现顺序在名称后加编号，例如 `a%o_1`、`a%o_2`，编号遇到已有名称时跳过。没有 `name` 的成员使用纯数字后缀。

JetBrains 插件为 `.gui` 和 `.gfx` 中已知的可重复对象默认生成虚拟键，包括只出现一次的 `containerWindowType`、`buttonType`、`spriteType` 或 `pdxmesh`。规则应用于相应的对象成员，`name`、`position` 和 GUI 中的 `spriteType = GFX_icon` 等普通成员沿用其常规规则。编辑 `.gui.efdf` 或 `.gfx.efdf` 时，这些可重复对象成员缺少虚拟后缀会收到弱警告。

使用插件编写覆盖时，点击 **Preview Lifted Base** 查看底稿的实际完整键。使用 CLI 时，给 `lift` 和 `compile` 传入相同的 `--virtual-key`。上面的示例涉及容器和按钮，可以这样查看原生底稿：

~~~powershell
paraweave lift main.gui --virtual-key containerWindowType --virtual-key buttonType
~~~

### 从其他文件取对象

`&get_object` 写在成员位置。它从指定文件取出完整的对象成员 `完整键 = { ... }`，展开到指令所在的位置。`file` 指定源文件，`path` 指定对象路径。`rename` 可选，指定展开后的完整键。`with` 可选，用现有对象合并规则修改所取对象的内部成员。例如：

~~~efdf
technologies = {
    &get_object = {
        file = "!{upstream}/common/technologies/artillery.txt"
        path = technologies::antiair6
        with = { navy_anti_air_attack_factor = 0.05 }
    }
}
~~~

`path` 从目标文件根对象开始，用 `::` 连接完整键。虚拟后缀照常写，例如 `root::item%2`。键名含字面 `::` 时，只给该段加引号，例如 `root::"literal::key"`。可在同一个输出文件中从多个源文件取成员。

PDX 源按独立提升的规则读取，`@变量` 原样保留。EFDF 源直接读取显式声明，所取成员内部的宏引用、参数和指令进入调用文件后才求值。路径只能经过源文件里显式写出的对象层级。调用方负责提供所需的定义或引用。编译器保护读取过的源文件，生成产物时会拒绝覆盖它们。

### 批量获取对象

`&get_object_all` 获取指定对象下的所有直接具名对象成员，按源文件顺序展开，保留完整键。`path` 可选，省略时选择源文件的根对象。`file` 支持和 `&get_object` 相同的路径写法，`with` 可选并分别修改每个选中对象。

~~~efdf
&get_object_all = {
    file = "!{vanilla}/common/military_industrial_organization/organizations/00_generic_organization.txt"
    filter = {
        require = [allowed]
        exclude = [disabled]
    }
    with = { allowed = { &replace = true always = yes } }
}
~~~

`filter` 可选。`require` 指定必须全部存在的直接具名成员的完整键，`exclude` 指定任意存在即排除候选对象的完整键。两个名单均可省略。成员值可以是标量、对象、数组或裸值，筛选只依据完整键的存在性。筛选先于 `with`，范围限于候选对象的直接成员。

原生 PDX 源使用提升后的对象成员，跳过属性、数组成员和匿名对象。直接读取 EFDF 源时，批量获取显式声明的对象值，筛选依据显式声明的静态完整键；所取对象内的引用和指令在调用文件中求值。空选择不会生成成员。`rename` 用于单对象的 `&get_object`。

### 在底稿中批量修改对象

带 `&modifier_file` 头指令的文件可以省略 `&get_object` 和 `&get_object_all` 的 `file`，引擎使用已构建的直接底稿。显式指定同一底稿路径时也使用已构建的底稿。普通文件必须提供 `file`。`&get_object_all` 省略 `path` 时仍从根对象选取。

~~~efdf
&modifier_file = "!{vanilla}/common/military_industrial_organization/organizations/00_generic_organization.txt"

&get_object_all = {
    filter = { require = [allowed] }
    with = { allowed = { &replace = true always = yes } }
}
~~~

选择和筛选以直接底稿为依据。当底稿对象所在父级与指令的当前对象路径一致、完整键相同且当前成员仍是对象时，`with` 直接修改当前已积累的对象，保留此前写入的其他成员。当前成员缺失或已变为其他值类型时，取回源对象并应用 `with`，按普通赋值规则写入。其他层级的获取以及使用不同完整键的获取按常规展开、合并和修改规则处理。

两个获取指令都按出现顺序展开成员。`&replace = true` 或 `成员 = &delete` 可以清除先前的获取结果，后续获取也可以重新填充已删除的对象。`&delete = […]`、`&keep = […]` 等最终筛选指令在展开和合并完成后生效。

## 对象定位

在要定位的具名对象内部写一条定位指令。普通 EFDF 文件和局部覆盖文件都支持定位。指令控制该对象在父对象中的顺序。

| 写法 | 含义 |
| --- | --- |
| `&position = first` | 把对象加入父对象的首组。 |
| `&position = last` | 把对象加入父对象的尾组。 |
| `&before = 锚点` | 把对象放到同级锚点之前。 |
| `&after = 锚点` | 把对象放到同级锚点之后。 |

~~~efdf
layout = {
    title = "Fleet"
    footer = { &position = last text = "End" }
    panel = { &after = title visible = yes }
    header = { &position = first text = "Header" }
    hint = { &before = actions text = "Choose an action" }
    actions = [close]
}
~~~

输出顺序是 `header`、`title`、`panel`、`hint`、`actions`、`footer`。

相对定位的锚点是父对象中的直接成员，可以是属性、数组成员或对象成员。使用解析后的完整键，包含成员的 `%` 虚拟后缀，例如 `iconType%background`。覆盖原版文件时，可以用 `lift` 或插件的 **Preview Lifted Base** 查看完整键。定位指令写在具名对象里，数组元素沿用数组顺序。已有对象和新加入的对象都可以参与定位。对象内部的 `&replace = true` 清空该对象的成员，已声明的自身定位在最后排序时生效。

模板展开、对象合并及保留和删除筛选完成后，每层覆盖分别确定顺序。首组、常规成员、尾组依次输出。同一首尾组内，以及同一锚点同侧的多个对象，按展开顺序排列。以首组或尾组内的对象为锚点时，相对定位的对象随锚点进入该组。锚点缺失、已删除、被筛除、有歧义或形成循环时，编译报错。

## 编译命令

编译处理顺序如下。

1. 建立显式提供的引用文件索引，解析当前 EFDF 文件，检查头指令、产物名称和 `&import`。
2. 读取底稿。原生 PDX 按提升规则生成对象树，EFDF 底稿递归完成自身的编译及排序。
3. 进入每个对象时注册同作用域内的全部 `&define`，然后按出现顺序处理正文。参数引用和定义引用按需求值。`&use`、`&repeat`、`&get_object` 和 `&get_object_all` 在各自的位置展开成员。`=` 按完整键合并或替换，`+=` 追加，`: existing` 在对应成员写入前检查。`= &delete` 标记删除，`&replace = true` 清空当前对象已积累的成员以及保留、删除和去重清单。
4. 正文处理期间收集 `&keep`、`&keep_all`、`&delete`、`&delete_all`、`&unique` 和定位指令。每一层覆盖完成合并后，根据保留和删除清单确定可见成员，并计算 `&position`、`&before`、`&after` 的最终顺序。
5. 按最终顺序生成 PDX 或 HOI4 本地化产物。输出时应用成员筛选和 `&unique`，检查不合法的去重目标，并移除虚拟后缀。只有编译成功、输出路径通过检查的结果才会写入文件。

~~~powershell
paraweave compile fleet.txt.efdf --reference fleet.ref.efdf -o fleet.txt
paraweave compile position.gui.efdf --paths local.paths.efdf --virtual-key containerWindowType --virtual-key buttonType -o position.gui
paraweave compile-all fleet.txt.efdf position.gui.efdf --reference fleet.ref.efdf --paths local.paths.efdf --virtual-key containerWindowType --virtual-key buttonType -o out
~~~

`--reference` 可重复提供多份引用文件，`--paths` 传入一份路径表。未指定 `-o` 时，单文件编译把 PDX 写到标准输出。批量编译需要输出目录，可以用 `--root` 保留相对于指定目录的层级。

批量编译只为数据文件生成产物。各命令会保护本次输入文件和实际读取的底稿，防止输出覆盖它们。

Kotlin 和 Java 调用方可使用 `ParaWeaveEngine.compile` 或 `compileAll` 编译带 `&modifier_file` 的覆盖文件。通过 `CompileOptions.readFile` 提供内存中的底稿，默认从磁盘读取。

## JetBrains 插件

### 文件与项目管理

ParaWeave 工具窗口中的 **References** 和 **Paths** 用于预览和编译。引用列表显示 `&export` 名称和启用复选框，悬停显示路径及错误信息。名称相同的条目按路径区分，无法读取或解析的引用条目会被禁用。可从 `.ref.efdf` 和 `.paths.efdf` 的右键菜单分别使用 **Add to ParaWeave References** 和 **Use as ParaWeave Path Table** 添加引用、选择路径表。文件选择器从当前项目根目录打开。

通过项目树的 **New → EFDF File** 新建文件，可以选择 `.txt.efdf`、`.gui.efdf`、`.gfx.efdf`、`.yml.efdf`、`.ref.efdf`、`.paths.efdf` 和 `.mod.efdf` 后缀，默认只附加 `.efdf`。创建引用文件时，默认勾选 **Add to References**。填写合法的导出名称后，生成包含该名称的 `&export` 和空 `&define` 块，加入引用列表并把光标放在定义块内。取消勾选会禁用导出名称输入。未填写导出名称或未勾选时，创建带空 `&export` 的模板，光标位于其字符串内部。

当前编辑的 `.txt`、`.gui`、`.gfx` 或 HOI4 本地化 `.yml` 可以通过 **Lift File** 提升，也可以从项目树的右键菜单使用 **Lift to EFDF**。产物写入源文件目录。目标 EFDF 已存在时提示失败。GUI/GFX 提升应用内置的可重复对象规则。

项目树和编辑器标签用紫色字母标识有编译产物的源文件，例如 `GUI`、`GFX`、`TXT` 和 `YML`。引用文件、模组描述和路径表使用金色的 `REF`、`MOD` 和 `PTH`。图标在编译前即可显示。

### 预览和编译

**Preview** 根据当前编辑快照打开只读的编译结果。带 `&modifier_file` 的文件可用 **Open Base File** 在编辑器中打开底稿，或用 **Preview Lifted Base** 打开只读的底稿提升结果。EFDF 底稿直接预览原文本。

编译预览和底稿提升预览分别保存在 IDE 系统缓存的项目专属目录。成功刷新会覆盖同类预览并更新标签，后缀变化时替换标签。刷新失败时，工具窗口显示可换行的诊断，并保留上次成功的结果。停在预览标签时，预览操作继续使用对应的源文件。正式产物可用 **Compile File** 或 **Compile Mod** 写出。项目树按引擎算出的产物名折叠同目录文件，包含 `&output_name` 改名和 `&loc` 添加语言后缀的产物。

**Compile File** 编译当前数据文件。**Compile Mod** 收集项目下的可编译 EFDF 数据文件，通过批量编译写出各自的产物。两种操作都使用已启用的引用文件和选定的路径表。

### 编辑辅助与诊断

编辑器支持缩进、`#` 注释和 `#region` 折叠。删除换行合并代码行时会补上必要的空白，保留成员及花括号的间隔。

在 `@name(…)` 的实参列表内调用 **Parameter Info**（默认 Windows 键位 `Ctrl+P`），可以查看签名与默认值。参数提示按位置或名称高亮对应形参，命名补全会跳过已有实参的形参。对宏名、命名实参或定义体的参数引用可以使用 **Go to Declaration**，对声明可以使用 **Find Usages**。跨文件解析遵循 `&import` 和工具窗口中启用的 **References**，支持直接读取编辑器中的声明。

对于 `@build(scout, 12, role = patrol)`，编辑器在 `scout` 和 `12` 前分别显示 `id:` 和 `cost:`。可以在 **Settings → Editor → Inlay Hints** 的参数分类中关闭 EFDF 的行内提示。

输入 `@` 可以补全当前作用域可见的定义和已导入、已启用的引用名称，例如 `@fleet::`。输入 `::` 后可补全该引用文件下的定义。宏候选附带参数签名，悬停在引用名上可查看签名、定义体片段和声明位置。

在 `&repeat`、`&get_object`、`&get_object_all` 及其 `filter` 的直接成员位置可补全固定成员。候选会按文件头标明必填或可选，并跳过已填写的成员。选中候选会插入对应的赋值格式，已有赋值会保留。

在覆盖文件的成员键后输入 `:` 可以补全 `existing = `，随后可输入任意合法值。已有运算符会保留。编辑器按当前 References、Paths 和底稿快照显示 `: existing` 的目标错误，编译预览也会显示完整路径。

在具名对象内可补全 `&before`、`&after` 和 `&position`。`&position` 提供 `first` 和 `last` 值补全。编辑器标出非法位置值和同一块中的重复定位指令，预览和编译会结合最终成员检查锚点。
