# EFDF 语法参考

本文以 ParaWeaveEngine 2.9.0 为准。EFDF 将 PDX 数据、模板和局部覆盖写在同一种语法中。

## 文件类型

| 文件名示例 | 用途 |
| --- | --- |
| `fleet.txt.efdf`、`main.gui.efdf`、`models.gfx.efdf` | 编译成 PDX。批量编译时去掉最后的 `.efdf`，保留其余文件名。 |
| `fleet.ref.efdf` | 引用文件，导出供数据文件调用的定义。 |
| `local.paths.efdf` | 路径表，维护别称与本机绝对目录的对应关系。 |
| `fleet.mod.efdf` | 模组信息清单。各字段及写法见 [模组信息模板](../xxx.mod.efdf)。 |

引用文件和两类配置文件各自作为编译输入或元数据使用。它们本身没有 PDX 产物。模组清单用于记录信息，编译器只读取显式传入的路径表与引用文件来解析相应引用。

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

`&define` 在当前对象内定义常量或模板。定义在该对象及其子对象可见，内层同名定义优先，同一作用域内重复定义会报错。宏在定义处的作用域解析其他定义。

- `@name` 读取本文件作用域内的定义。`@文件标识::name` 读取显式导入的定义。
- `@entry(id = scout, cost = 8)` 用命名实参调用模板。调用括号紧跟宏名，实参之间用逗号，可写尾逗号。显式实参覆盖调用处继承的同名参数。
- 独立的 `${name}` 保留值类型和引号属性，可传递对象或数组。嵌在裸键名、虚拟后缀、裸值或格式字符串中时，参数必须是标量。
- 用 `${amount = 'low'}` 为这一处参数指定默认值。只有当前参数作用域缺少 `amount` 时才使用它。没有默认值的缺失参数会报错。标量默认值可以是数字、单引号裸词或双引号字符串，例如 `${tier = 1}` 和 `${label = "Low tier"}`。独立使用时保留默认值的引号属性，拼接时使用标量文本。
- 独立参数可以用 `[]` 数组字面量作默认值。数组可以为空，也可以包含字面数组或对象。例如 `${dependencies = []}` 和 `${dependencies = [{ tech = required_tech }]}`。显式传入的空数组优先于默认值。
- `f"…"` 和 `f'…'` 解析参数插值。前者输出带引号的字符串，后者输出一个裸词。在格式串中用 `$$` 表示字面的 `$`。默认文本可使用与格式串不同的引号，例如 `f"Tier: ${amount = 'low'}"`。使用与外层相同的引号时，以反斜杠转义内层引号。
- 参数名和宏名使用由 ASCII 字母、数字和下划线组成的标识符，第一个字符为字母或下划线。插值后的键名和虚拟后缀分别作为完整文本使用。

~~~efdf
&define = {
    build_entry = {
        ${id}_entry = {
            label = f"Ship ${id}"
            cost = ${cost}
            roles = ${roles}
        }
    }
}
&use = @build_entry(id = scout, cost = 8, roles = (escort patrol))
~~~

`&use` 把对象或者对象数组的成员展开到当前对象。单独将一个宏写在普通字段右侧时，求值结果作为该字段的值。

### 引用文件

引用文件根部写一个 `&export` 和所需的 `&define`。`&export` 指定引用标识，数据文件通过根级的 `&import` 声明要使用的标识，并在编译时显式传入引用文件。引用标识可以是 ASCII 字母、数字和下划线组成的标识符，第一个字符为字母或下划线。同一次编译的引用标识唯一。

`fleet.ref.efdf` 导出以下定义。

~~~efdf
&export = "fleet_templates"
&define = { default_speed = 15 }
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

省略 `modifiers` 时，下面的循环使用空数组。传入 `modifiers = [{ block = { factor = 2 } } { block = { factor = 3 } }]` 时，两轮生成的虚拟键分别为 `modifier%0` 和 `modifier%1`。

~~~efdf
&repeat = {
    items = ${modifiers = []}
    template = { modifier%${index} = ${block} }
}
~~~

## 删除、数组去重、重置和裸条目

| 写法 | 效果 |
| --- | --- |
| `field = &delete` | 将同一完整键的成员标记为删除。后一次赋值可以用新值重建该成员。 |
| `&delete = [field button%old]` | 在生成和合并完成后，删除当前对象中匹配完整键的成员。 |
| `&unique = [categories names%0]` | 在输出时按完整键对当前对象中的指定标量数组去重。 |
| `&replace = true` | 清空当前对象到这一位置为止已积累的成员、删除清单和去重清单。模板展开时，重置作用于该模板自己的对象。 |
| `unit = &bare` | 输出无赋值的裸条目 `unit`。 |
| `&bare = { x = 1 }` | 向当前对象输出一个匿名块。 |

指令分隔符可以写成 `=` 或 `:`。`&import`、`&delete` 和 `&unique` 的方括号清单允许用空白或逗号分隔，也可写尾逗号。数组值的元素用空白分隔。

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

路径表的每个键都是唯一别称，值为双引号包裹的绝对目录。`!{别称}` 只在 `&modifier_file` 内展开，可以在同一字符串中写多次。展开值末尾没有 `/`，分隔符在路径字符串里显式写出。编译器按展开后的完整字符串解析路径，未知的别称会报错。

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

## 编译命令

~~~powershell
paraweave compile fleet.txt.efdf --reference fleet.ref.efdf -o fleet.txt
paraweave compile position.gui.efdf --paths local.paths.efdf --virtual-key containerWindowType --virtual-key buttonType -o position.gui
paraweave compile-all fleet.txt.efdf position.gui.efdf --reference fleet.ref.efdf --paths local.paths.efdf --virtual-key containerWindowType --virtual-key buttonType -o out
~~~

`--reference` 可重复提供多份引用文件，`--paths` 传入一份路径表。未指定 `-o` 时，单文件编译把 PDX 写到标准输出。批量编译需要输出目录，可以用 `--root` 保留相对于指定目录的层级。

JetBrains 插件的 ParaWeave 工具窗口提供 References 和 Paths 配置，并将这些输入用于预览、单文件编译和模组编译。**Preview** 在 IDE 编辑器中打开只读的编译结果，**Preview Lifted Base** 打开只读的底稿提升结果。编译诊断显示在工具窗口。完整工作流见 [JetBrains 插件](../README.md#jetbrains-插件)。
