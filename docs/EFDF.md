# EFDF 语法参考

本文以 ParaWeaveEngine 2.13.0 为准。EFDF 用同一种语法编写 PDX 数据、HOI4 本地化、模板和局部覆盖。

## 文件类型

| 文件名示例 | 用途 |
| --- | --- |
| `fleet.txt.efdf`、`main.gui.efdf`、`models.gfx.efdf` | 编译成 PDX。默认产物名去掉最后的 `.efdf`。 |
| `fleet.yml.efdf` | 编译成 HOI4 本地化 YML。用 `&loc` 指定语言。 |
| `fleet.ref.efdf` | 引用文件，导出供数据文件调用的定义。 |
| `local.paths.efdf` | 路径表，维护别称与本机绝对目录的对应关系。 |
| `fleet.mod.efdf` | 模组信息清单。各字段及写法见 [模组信息模板](../xxx.mod.efdf)。 |

引用文件和两类配置文件各自作为编译输入或元数据使用。它们本身没有 PDX 产物。模组清单用于记录信息，编译器只读取显式传入的路径表与引用文件来解析相应引用。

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

`&output_name` 也可用于普通 EFDF，放在文件头，值只写基本名。扩展名继续由源文件类型决定，例如 `main.gui.efdf` 加上 `&output_name = "fleet_ui"` 后生成 `fleet_ui.gui`。命令行单文件的显式 `-o` 可以指定完整目标路径，批量编译的 `-o` 指定产物目录。

## 对象、值和注释

文件使用 UTF-8，可带 BOM。文件根是对象，可以省略最外层花括号。对象成员写成 `键 操作符 值`。对象成员与普通数组元素用空白分隔，空格和换行等价。`#` 到行尾是注释。编辑器支持把成对的 `#region` 和 `#endregion` 用作折叠区域。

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

`&define` 在当前对象内定义常量或模板，每个定义都写签名。无参数的定义也写 `name()`。定义在该对象及其子对象可见，内层同名定义优先，同一作用域内重复定义会报错。宏在定义处的作用域查找其他定义。

- `name(id, cost = 8, roles = []) = 值` 声明一个必填参数 `id` 和两个有默认值的参数 `cost`、`roles`。签名里的参数以逗号分隔，可写尾逗号。默认值可以是标量、字面数组或字面对象，也可以为空数组或空对象。定义体中的 `${参数名}` 引用该值，默认值统一写在签名中。
- `@name(id = scout)` 按名称传入实参。调用括号紧跟宏名，实参用逗号分隔，可写尾逗号。缺少必填参数、传入未知参数或重复传同一个参数都会报错。只在省略实参时使用默认值，显式传入的空数组、空对象或空字符串均有效。没有实参时也可写 `@name`。
- 宏只接收本次调用的实参与签名默认值。调用另一个宏时，用 `@other(id = ${id})` 显式传递变量。`&repeat` 的 `template` 调用宏时遵循相同规则。
- 独立的 `${name}` 保留标量、数组或对象的值类型和引号属性。嵌在裸键、虚拟后缀、裸值或格式字符串中时，参数必须是标量。`f"…"` 输出带引号的字符串，`f'…'` 输出裸词。格式串中用 `$$` 表示字面的 `$`。
- 宏名和形参名使用 ASCII 字母、数字和下划线，第一个字符为字母或下划线。插值后的键名和虚拟后缀分别作为完整文本使用。`&define` 之外的参数位置仍可写局部默认值，如独立的 `${rows = []}`。

~~~efdf
&define = {
    build_entry(id, cost = 8, roles = (escort patrol)) = {
        ${id}_entry = {
            label = f"Ship ${id}"
            cost = ${cost}
            roles = ${roles}
        }
    }
}
&use = @build_entry(id = scout)
~~~

`@name` 读取本文件作用域内的定义，`@文件标识::name` 读取显式导入的定义。`&use` 把对象或对象数组展开到当前对象。把宏调用写在普通字段右侧时，求值结果作为该字段的值。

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

指令分隔符可以写成 `=` 或 `:`。`&import`、`&delete`、`&delete_all`、`&keep`、`&keep_all` 和 `&unique` 的方括号清单允许用空白或逗号分隔，也可写尾逗号。数组值的元素用空白分隔。

### 按键名删除

`&delete = [path%3]` 精确删除指定完整键。`&delete_all = [path]` 只匹配解析后的键名，会删除当前对象下的 `path`、`path%3` 和 `path%custom` 等成员。清单中只写键名，带虚拟后缀的 `&delete_all = [path%3]` 会报错。匹配范围是当前对象的直接成员，`path_cost` 和子对象中的 `path` 会保留。缺少匹配项时跳过。

~~~efdf
TECH_ban_tech = {
    &delete = [folder%old]
    &delete_all = [path]
}
~~~

两条删除指令都可以放进宏，也都作用于底稿和后续展开生成的成员。`&replace = true` 会清空当前对象已收集的删除清单。`delete = [...]` 是普通字段，删除指令要带 `&`。

### 保留对象成员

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

输出保留 `folder`、`start_year` 和两条 `path`（`path%1`、`path%custom`）。删除优先，`path%3` 即使满足保留条件也会被移除。对象只给出空保留名单时，如 `&keep = []`，其具名成员全部被筛掉。被筛掉的对象无法用作 `&before` 或 `&after` 的锚点。

### 数组去重

`&unique` 在模板展开、对象合并和数组追加完成后执行。`[]` 和 `()` 都保留各元素首次出现的顺序以及原有的括号类型。判重使用元素编译后的文本和引号属性。因此 `naval` 与 `'naval'` 视为同一项，`"naval"` 则单独保留。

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

路径表的每个键都是唯一别称，值为双引号包裹的绝对目录。`&modifier_file` 和 `&get_object` 的 `file` 参数共用 `!{别称}` 展开规则，同一字符串中可以写多个别称。展开值末尾没有 `/`，分隔符在路径字符串里显式写出。编译器按展开后的完整字符串解析路径，未知的别称会报错。

下面的 `position.gui.efdf` 覆盖底稿中 `main_window` 容器下的 `close_button` 按钮坐标。

~~~efdf
&modifier_file = "!{vanilla}/interface/main.gui"

guiTypes = {
    containerWindowType%main_window = {
        buttonType%close_button = { position = { x = 240 } }
    }
}
~~~

### 核对底稿的完整键

覆盖按提升后的完整键匹配。提升时，同一父对象中的重复键会得到虚拟后缀。唯一的 `name` 值直接用作后缀。同键同名的成员按出现顺序在名称后加编号，例如 `a%o_1`、`a%o_2`，编号遇到已有名称时跳过。没有 `name` 的成员使用纯数字后缀。

JetBrains 插件为 `.gui` 和 `.gfx` 中已知的可重复对象默认生成虚拟键，包括只出现一次的 `containerWindowType`、`buttonType`、`spriteType` 或 `pdxmesh`。规则应用于对象声明，`name`、`position` 和 GUI 中的 `spriteType = GFX_icon` 引用属性仍按普通字段处理。编辑 `.gui.efdf` 或 `.gfx.efdf` 时，这些对象声明缺少虚拟后缀会收到弱警告。

使用插件编写覆盖时，点击 **Preview Lifted Base** 查看底稿的实际完整键。使用 CLI 时，给 `lift` 和 `compile` 传入相同的 `--virtual-key`。上面的示例涉及容器和按钮，可以这样查看原生底稿：

~~~powershell
paraweave lift main.gui --virtual-key containerWindowType --virtual-key buttonType
~~~

### 插入新对象

在带有 `&modifier_file` 的数据文件里，把 `&before` 或 `&after` 写在要插入的新对象内部。每个新对象可以指定一个位置。右侧写同一父对象内锚点的完整键，虚拟后缀与 `lift` 结果一致。

~~~efdf
&modifier_file = "!{vanilla}/interface/example.gui"

guiTypes = {
    iconType%badge = {
        &after = iconType%background
        name = "badge"
    }
    iconType%hint = {
        &before = buttonType%close
        name = "hint"
    }
}
~~~

模板和 `&repeat` 展开、对象合并后，`badge` 插到背景控件之后，`hint` 插到关闭按钮之前。同一个锚点同一侧有多个新对象时，保留它们的展开顺序。新对象也可以引用本次覆盖中加入的兄弟对象作为锚点。指令作用域随当前对象结束。已有对象保留原位，数组元素沿用数组的顺序规则。

缺少 `&modifier_file` 时，编译器发出警告并忽略定位指令，插件在编辑器中标出同一警告。锚点缺失、已删除、有歧义、指向非对象，或者定位关系形成循环时，编译报错。

### 从其他文件取对象

`&get_object` 写在成员位置。它从指定文件取出完整的 `键 = { ... }`，展开到指令所在的位置。`rename` 可选，指定展开后的完整键。`with` 可选，用现有对象合并规则修改所取对象的内部属性。例如：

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

## 编译命令

编译先解析当前文件并检查 `&import`，再读取和构建底稿。对象中的字段写入、`+=`、`&use`、`&repeat`、`&get_object` 和 `&replace` 按出现顺序处理。编译器在进入对象时就注册同作用域的全部 `&define`。

每一层覆盖完成合并后，在保留和删除规则筛出的可见对象中计算 `&before` 和 `&after` 的位置。最终输出时应用成员筛选，再对可见的 `&unique` 目标去重或报告类型错误。只有编译成功、输出路径通过检查的结果才会写入文件。

~~~powershell
paraweave compile fleet.txt.efdf --reference fleet.ref.efdf -o fleet.txt
paraweave compile position.gui.efdf --paths local.paths.efdf --virtual-key containerWindowType --virtual-key buttonType -o position.gui
paraweave compile-all fleet.txt.efdf position.gui.efdf --reference fleet.ref.efdf --paths local.paths.efdf --virtual-key containerWindowType --virtual-key buttonType -o out
~~~

`--reference` 可重复提供多份引用文件，`--paths` 传入一份路径表。未指定 `-o` 时，单文件编译把 PDX 写到标准输出。批量编译需要输出目录，可以用 `--root` 保留相对于指定目录的层级。

批量编译只为数据文件生成产物。各命令会保护本次输入文件和实际读取的底稿，防止输出覆盖它们。

## JetBrains 插件

ParaWeave 工具窗口中的 **References** 和 **Paths** 用于预览和编译。**Preview** 根据当前编辑快照打开只读的编译结果。带 `&modifier_file` 的文件可用 **Open Base File** 在编辑器中打开底稿，或用 **Preview Lifted Base** 打开只读的底稿提升结果。EFDF 底稿直接预览原文本。

编译预览和底稿提升预览分别保存在 IDE 系统缓存的项目专属目录。成功刷新会覆盖同类预览并更新标签，后缀变化时替换标签。刷新失败时，工具窗口显示可换行的诊断，并保留上次成功的结果。停在预览标签时，预览操作继续使用对应的源文件。正式产物可用 **Compile File** 或 **Compile Mod** 写出。项目树按引擎算出的产物名折叠同目录文件，包含 `&output_name` 改名和 `&loc` 添加语言后缀的产物。

在 `@name(…)` 的实参列表内调用 **Parameter Info**（默认 Windows 键位 `Ctrl+P`），可以查看签名与默认值。参数名补全会显示可用形参。对宏名、命名实参或定义体的参数引用可以使用 **Go to Declaration**，对声明可以使用 **Find Usages**。跨文件解析遵循 `&import` 和工具窗口中启用的 **References**，支持直接读取编辑器中的声明。
