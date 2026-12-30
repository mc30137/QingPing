package com.qingping.clean;

public final class RuleInputTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static void invalid(int type, String pkg, String value, String delay, RuleInput.Error error) {
        RuleInput input = RuleInput.parse(type, pkg, value, delay);
        check(input.rule == null && input.error == error, "错误输入 " + error);
    }

    public static void main(String[] args) {
        String pkg = "test.app";
        for (String bad : new String[]{"\ufeffskip", "a\nb", "x\r", "\0", "\ufffd", "\ud800", "x".repeat(4097)}) {
            invalid(Rule.TYPE_TEXT, pkg, bad, "", RuleInput.Error.FORMAT);
        }
        check(RuleInput.parse(Rule.TYPE_ID, pkg, "x".repeat(4096), "").rule != null, "长度上界");
        Rule global = RuleInput.parse(Rule.TYPE_TEXT, "  ", " ^Skip$ ", " ").rule;
        check(global.matchesPkg(pkg) && !global.builtin && global.delayMs == 0
                && global.pattern().matcher("skip").matches(), "空范围、空延迟和正则大小写");
        Rule id = RuleInput.parse(Rule.TYPE_ID, " test.app ", " skip ", " 10000 ").rule;
        check(id.pkg.equals(pkg) && id.value.equals("skip") && id.delayMs == 10000, "修剪输入与上限");
        for (String value : new String[]{"-1", "10001", "1.5", "oops", "99999999999999999999"}) {
            invalid(Rule.TYPE_ID, pkg, "close", value, RuleInput.Error.DELAY);
        }
        invalid(-1, pkg, "skip", "0", RuleInput.Error.TYPE);
        invalid(Rule.TYPE_TEXT, pkg, "(", "0", RuleInput.Error.REGEX);
        invalid(Rule.TYPE_TEXT, pkg, "  ", "0", RuleInput.Error.EMPTY);
        invalid(Rule.TYPE_SPECIAL_PKG, "com.tencent.mm", "", "0", RuleInput.Error.SPECIAL);
        Rule campus = RuleInput.parse(Rule.TYPE_SPECIAL_PKG, Rule.SPECIAL_PKG, "", "").rule;
        check(campus.value.equals("special") && campus.matchesPkg(Rule.SPECIAL_PKG), "校园专属默认值");
        for (int type : new int[]{Rule.TYPE_XY, Rule.TYPE_IMG_AD_XY}) {
            invalid(type, "", "1,2", "0", RuleInput.Error.SCOPE);
            invalid(type, "test.*", "1,2", "0", RuleInput.Error.SCOPE);
            invalid(type, pkg, "-1,900", "0", RuleInput.Error.XY);
            invalid(type, pkg, "1,2,", "0", RuleInput.Error.XY);
        }
        invalid(Rule.TYPE_IMG_AD_XY, pkg, "1001,0", "0", RuleInput.Error.PERCENT);
        check(RuleInput.parse(Rule.TYPE_IMG_AD_XY, pkg, "0,1000", "0").rule != null,
                "图片广告坐标边界");
        check(RuleInput.parse(Rule.TYPE_XY, pkg, "1200,2200", "300").rule != null,
                "手动绝对坐标与千分比区分");
        for (String bad : new String[]{"(a?){2000000000}z", "(a|aa)+z", "(a+)+z", "(",
                "\\Q[\\E(a?){999999}", "(?:|a)".repeat(40) + "z", "(?x)(a+) +z",
                "(?:a*){1,3}", "a?".repeat(40) + "z", "(".repeat(500) + "x" + ")".repeat(500)}) {
            invalid(Rule.TYPE_TEXT, pkg, bad, "", RuleInput.Error.REGEX);
            Rule risky = new Rule(pkg, Rule.TYPE_TEXT, bad, 0, false);
            check(!RuleInput.validStored(risky), "旧规则同样受限");
            check(!RuleMatcher.matches(java.util.List.of(risky), pkg, 0, "aaaaaaaaaaaaaaa!", null, null),
                    "直接匹配也不能执行高风险表达式");
        }
        for (String regex : new String[]{"^(?:跳过|Skip)(?:\\s*\\d{1,2})?$", "^[+?*()]+$", "\\(跳过\\)"}) {
            Rule r = RuleInput.parse(Rule.TYPE_TEXT, pkg, regex, "10").rule;
            check(r != null && RuleInput.validStored(r), "常用正则与转义仍可用");
        }
        check(!RuleInput.validStored(new Rule(pkg, Rule.TYPE_ID, "skip", -1, false))
                && !RuleInput.validStored(new Rule(pkg, Rule.TYPE_ID, "skip", 10001, false))
                && !RuleInput.validStored(new Rule(pkg, Rule.TYPE_IMG_AD_XY, "1001,1", 0, false)),
                "异常延迟及坐标不能读改写");
        String huge = "Ab".repeat(500000) + "_skip";
        check(!RuleMatcher.matches(java.util.List.of(id), pkg, 0, null, null, huge)
                && RuleMatcher.matches(java.util.List.of(global), pkg, 0, "Skip", null, huge),
                "超长 ID 不参与匹配，独立的文字仍可用");
        System.out.println("RuleInputTest passed: " + checks);
    }
}
