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
        fuzz();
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

    private static void fuzz() {
        check(!RuleInput.validStored(null) && !RuleInput.boundedRegex(null)
                && new Rule("*", 0, null, 0, false).pattern() == null
                && !new Rule("*", 0, "x", 0, false).matchesPkg(null), "空规则不执行");
        for (String bad : new String[]{null, "null", "a..b", "a.", "a.*", ".b", "p\u200dq"}) {
            check(!RuleInput.validStored(new Rule(bad, Rule.TYPE_ID, "skip", 0, false))
                    && RuleInput.parse(Rule.TYPE_XY, bad, "1,2", "").rule == null, "损坏的包范围");
        }
        for (String bad : new String[]{"(a+)" + "\\Q\\E".repeat(3) + "+", "(a|aa)\\Q\\E{256}",
                "(a?)[a-z&&[^b]]".repeat(130), "(".repeat(33) + ")".repeat(33),
                "[".repeat(2000) + "a" + "]".repeat(2000), "()".repeat(2000), "a|".repeat(900),
                "\\c[(a+)+", "a{257}", "(?i)(?:a+)*", "(?x:a + )+"}) {
            invalid(Rule.TYPE_TEXT, "*", bad, "", RuleInput.Error.REGEX);
            check(new Rule("*", 0, bad, 0, false).pattern() == null, "直接编译同样受限");
        }
        for (String regex : new String[]{"[a-z&&[^b]]+", "[]a]+", "\\Q(a+)+\\E", "a{0,256}"}) {
            check(RuleInput.parse(0, "*", regex, "").rule != null, "正常字符类和字面量 " + regex);
        }
        java.util.Random random = new java.util.Random(0x77a2);
        String alphabet = "\\QE?i:x+*|[](){}^,$012ab跳过";
        for (int n = 0; n < 1024; n++) {
            StringBuilder s = new StringBuilder();
            int size = 1 + random.nextInt(64);
            for (int i = 0; i < size; i++) s.append(alphabet.charAt(random.nextInt(alphabet.length())));
            String raw = s.toString();
            boolean parsed = RuleInput.parse(0, "*", raw, "0").rule != null;
            check(parsed == RuleInput.validStored(new Rule("*", 0, raw, 0, false)),
                    "表单和存储解析一致 " + n);
        }
        for (int i = 0; i < 256; i++) {
            String raw = "x".repeat(i) + (char) (0xd800 + random.nextInt(2048)) + "y";
            invalid(Rule.TYPE_ID, "*", raw, "", RuleInput.Error.FORMAT);
        }
    }
}
