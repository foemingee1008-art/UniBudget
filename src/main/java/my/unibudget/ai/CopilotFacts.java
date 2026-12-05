package my.unibudget.ai;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.plans.PlanRepository.FinancialPlan;
import my.unibudget.plans.PlanRules;
import my.unibudget.reports.ReportMath;

/**
 * Deterministic Copilot, ported 1:1 from RC6 {@code LocalCopilot.answer} (lib/features/copilot/copilot_logic.dart).
 * It computes every figure and produces a complete reply in English, Bahasa Melayu or Chinese. It is both the
 * local fallback and the fact set ILMU is allowed to explain. Pure: takes a snapshot, no I/O.
 */
public final class CopilotFacts {

    private CopilotFacts() {
    }

    public static final List<String> TOPICS = List.of("overview", "spending", "goals", "forecast", "scenario",
            "subscriptions", "inbox");
    public static final List<String> LINKS = List.of("reports", "transactions", "plans", "simulator", "subscriptions",
            "inbox");

    public record Metric(String label, long sen) {
    }

    /**
     * @param factual false for refusals and "please clarify" replies: those are never sent to ILMU
     */
    public record Reply(String text, String title, List<Metric> metrics, List<Metric> bars, List<String> links,
                        String topic, boolean factual) {
    }

    /** Everything the answer may use, read from one consistent snapshot. */
    public record Snapshot(LocalDate today, long cashSen, long plannedSen, long flexibleSen, int draftCount,
                           List<LedgerRecord> recentRecords, List<FinancialPlan> plans, long monthlyIncomeSen,
                           int activeSubscriptions, long subscriptionMonthlySen, long subscriptionAnnualSen) {

        /** Snapshot without tracked subscriptions. */
        public Snapshot(LocalDate today, long cashSen, long plannedSen, long flexibleSen, int draftCount,
                        List<LedgerRecord> recentRecords, List<FinancialPlan> plans, long monthlyIncomeSen) {
            this(today, cashSen, plannedSen, flexibleSen, draftCount, recentRecords, plans, monthlyIncomeSen, 0, 0, 0);
        }
    }

    /** RC6 copilotRm: "RM1,234.50", negatives with a Unicode minus. */
    public static String rm(long sen) {
        long abs = Math.abs(sen);
        return (sen < 0 ? "−" : "") + String.format(Locale.ROOT, "RM%,d.%02d", abs / 100, abs % 100);
    }

    static final Pattern ZH = Pattern.compile("[\\u3400-\\u9fff]");
    static final Pattern MS = Pattern.compile("\\b(bagaimana|berapa|perbelanjaan|belanja|simpanan|matlamat|ramalan|kewangan|baki|pendapatan|langganan|bolehkah|jika|transaksi|saya|rekod)\\b");
    static final Pattern MUTATION = Pattern.compile("\\b(delete|transfer|pay|cancel|add transaction|change balance|buy for me|padam|bayar|pindah)\\b|删除|转账|付款|自动扣|帮我买|取消订阅");
    static final Pattern SCENARIO = Pattern.compile("what.if|\\b(if|simulate|simulation|afford|scenario|jika|bolehkah)\\b|如果|模拟|能买|假设");
    static final Pattern AMOUNT = Pattern.compile("RM\\s*([0-9]+(?:,[0-9]{3})*(?:\\.[0-9]{1,2})?)(?![\\d,]|\\.\\d)", Pattern.CASE_INSENSITIVE);
    static final Pattern SOURCE_SCENARIO = Pattern.compile("^What-if · (Spending|Plans|Income|Recurring) RM([0-9,]+(?:\\.[0-9]{1,2})?)", Pattern.CASE_INSENSITIVE);

    /** Detected reply language: "zh", "ms" or "en". */
    public static String language(String question) {
        String q = question.toLowerCase(Locale.ROOT);
        if (ZH.matcher(q).find()) {
            return "zh";
        }
        return MS.matcher(q).find() ? "ms" : "en";
    }

    public static Reply answer(String question, String requestedTopic, String source, Snapshot s) {
        String q = question.toLowerCase(Locale.ROOT);
        String lang = language(question);
        Tr t = new Tr(lang);
        String src = source == null ? "" : source;

        if (MUTATION.matcher(q).find()) {
            return new Reply(t.tr(
                    "I can explain or preview a change, but cannot change your records, make payments or cancel subscriptions. Open the relevant module to review it yourself.",
                    "我可以解释或模拟变化，但不会修改记录、付款或取消订阅。请到对应模块自行审核。",
                    "Saya boleh menerangkan atau mensimulasikan perubahan, tetapi tidak boleh mengubah rekod, membuat bayaran atau membatalkan langganan. Semak dalam modul berkaitan."),
                    "", List.of(), List.of(), List.of(), requestedTopic, false);
        }
        Matcher explicit = AMOUNT.matcher(question);
        boolean hasExplicit = explicit.find();
        Matcher sourceScenario = SOURCE_SCENARIO.matcher(src);
        boolean hasSourceScenario = sourceScenario.find();
        String topic = requestedTopic;
        if (SCENARIO.matcher(q).find() || (hasExplicit && "scenario".equals(topic))) {
            topic = "scenario";
        } else if (Pattern.compile("forecast|ramalan|预测|未来余额").matcher(q).find()) {
            topic = "forecast";
        } else if (Pattern.compile("subscription|langganan|订阅").matcher(q).find()) {
            topic = "subscriptions";
        } else if (Pattern.compile("\\b(inbox|pending|draft|draf|待审核|草稿)\\b").matcher(q).find()) {
            topic = "inbox";
        } else if (Pattern.compile("goal|priority|\\bplan\\b|matlamat|目标|计划|优先").matcher(q).find()) {
            topic = "goals";
        } else if (Pattern.compile("spending|expenses|belanja|perbelanjaan|支出|消费|花费").matcher(q).find()) {
            topic = "spending";
        } else if (Pattern.compile("overview|financially|balance|kewangan|baki|余额|财务").matcher(q).find()) {
            topic = "overview";
        }

        switch (topic) {
            case "scenario" -> {
                return scenario(question, q, src, hasExplicit ? explicit.group(1) : null,
                        hasSourceScenario ? sourceScenario : null, s, t);
            }
            case "spending" -> {
                return spending(s, t);
            }
            case "goals" -> {
                return goals(q, src, s, t);
            }
            case "forecast" -> {
                return forecast(s, t);
            }
            case "subscriptions" -> {
                String monthly = rm(s.subscriptionMonthlySen());
                int n = s.activeSubscriptions();
                return new Reply(t.tr(
                        n + " active tracked subscriptions. Estimated monthly cost: " + monthly + ". Unknown billing cycles are excluded from the estimate. Tracking does not cancel or pay a subscription.",
                        "目前追踪 " + n + " 个有效订阅，估计每月 " + monthly + "。未知周期不计入估算。追踪不会付款或取消订阅。",
                        n + " langganan aktif. Kos bulanan anggaran: " + monthly + ". Kitaran tidak diketahui dikecualikan. Tiada pembayaran atau pembatalan."),
                        t.tr("Subscription cost", "订阅费用", "Kos langganan"),
                        List.of(new Metric(t.tr("Monthly", "每月", "Bulanan"), s.subscriptionMonthlySen()),
                                new Metric(t.tr("Annual", "每年", "Tahunan"), s.subscriptionAnnualSen())),
                        List.of(), List.of("subscriptions"), topic, true);
            }
            case "inbox" -> {
                return new Reply(t.tr(
                        s.draftCount() + " pending drafts are not included in confirmed spending or current cash. Review them in Inbox before saving.",
                        s.draftCount() + " 笔待审核草稿尚未计入已确认支出或当前现金。请先在 Inbox 审核。",
                        s.draftCount() + " draf belum disahkan tidak termasuk dalam belanja atau tunai semasa. Semak Inbox dahulu."),
                        "", List.of(), List.of(), List.of("inbox"), topic, true);
            }
            default -> {
                boolean known = Pattern.compile("financial|overview|balance|cash|budget|doing|kewangan|baki|ringkasan|财务|余额|预算|情况")
                        .matcher(q).find();
                if (!known && !"overview".equals(topic)) {
                    return new Reply(t.tr(
                            "I can explain balances, spending, goals, forecasts, subscriptions and RM what-if scenarios. Ask about one of those topics.",
                            "我可以解释余额、支出、目标、预测、订阅和 RM 情景模拟。请选择相关主题提问。",
                            "Saya boleh menerangkan baki, belanja, matlamat, ramalan, langganan dan simulasi RM. Tanya tentang salah satu topik."),
                            "", List.of(), List.of(), List.of("reports"), "overview", false);
                }
                return overview(s, t);
            }
        }
    }

    /** Deterministic, localized next steps. No new amounts or financial writes. */
    static Reply withGuidance(Reply r, String question) {
        if (!r.factual()) return r;
        Tr t = new Tr(language(question));
        String guidance = switch (r.topic()) {
            case "scenario" -> {
                long before = r.metrics().get(0).sen();
                long after = r.metrics().get(1).sen();
                if (after < 0) yield t.tr(
                    "The simulated funds fall short. Compare a lower amount or later timing and keep essential expenses covered.",
                    "模拟后的可用资金不足。比较更低金额或延后时间，优先保留必要开支。",
                    "Dana simulasi tidak mencukupi. Bandingkan amaun lebih rendah atau masa lain dan utamakan keperluan asas.");
                if (after < before) yield t.tr(
                    "This leaves less flexibility for unrecorded expenses. Compare a lower amount and check upcoming essentials before deciding.",
                    "模拟后可用资金减少。决定前比较更低金额，并检查即将发生的必要开支。",
                    "Baki fleksibel berkurang. Bandingkan amaun lebih rendah dan semak keperluan akan datang sebelum membuat keputusan.");
                yield t.tr("Check whether the expected event is reliable. Compare timing before changing a plan; the estimate is not current cash.",
                    "检查预期事件是否可靠，并比较时间安排后再调整计划；估计并非当前现金。",
                    "Semak kebolehpercayaan peristiwa dijangka. Bandingkan masa sebelum mengubah pelan; anggaran bukan tunai semasa.");
            }
            case "spending" -> t.tr("Review repeated discretionary purchases in Transactions and compare comparable periods. Keep necessary spending separate; incomplete records can distort the trend.",
                "在 Transactions 检查重复的非必要消费，并比较相同长度的期间。必要开支应单独考虑，记录不完整会影响趋势。",
                "Semak pembelian pilihan berulang dan bandingkan tempoh setara. Asingkan keperluan; rekod tidak lengkap boleh mengelirukan trend.");
            case "goals" -> t.tr("Review the priority order and upcoming essential bills before allocating more. Compare a smaller allocation or a later goal date.",
                "增加分配前检查优先顺序与必要账单。比较较小的分配或较晚的目标日期。",
                "Semak keutamaan dan bil penting sebelum menambah peruntukan. Bandingkan peruntukan kecil atau tarikh matlamat kemudian.");
            case "forecast" -> t.tr("Check the lower estimate against upcoming essentials. Update expected income and outflows if your circumstances change.",
                "将较低预测值与即将发生的必要开支对照。情况变化时更新预期收入和支出。",
                "Bandingkan anggaran rendah dengan keperluan akan datang. Kemas kini pendapatan dan aliran keluar dijangka jika keadaan berubah.");
            case "subscriptions" -> t.tr("Review renewal dates and whether each subscription is still useful. Consider which optional costs you could reduce without losing essential services.",
                "检查续费日期及订阅是否仍有用途，考虑哪些非必要费用可以减少，同时保留必要服务。",
                "Semak tarikh pembaharuan dan kegunaan setiap langganan. Pertimbang kos pilihan yang boleh dikurangkan tanpa menjejaskan perkhidmatan penting.");
            case "inbox" -> t.tr("Prioritize unclear or possibly duplicate entries; do not confirm an amount you cannot verify.",
                "优先处理不明确或可能重复的记录，不确认无法验证的金额。",
                "Utamakan rekod tidak jelas atau mungkin berganda; jangan sahkan amaun yang tidak dapat disemak.");
            default -> {
                long flexible = r.metrics().get(1).sen();
                yield flexible <= 0 ? t.tr("Review upcoming essentials and optional commitments first; avoid treating expected income as available funds.",
                    "优先检查必要开支与可调整的承诺，不要把预期收入当成可用资金。",
                    "Semak keperluan dan komitmen pilihan dahulu; jangan anggap pendapatan dijangka sebagai dana tersedia.")
                    : t.tr("Keep planned essentials protected. Check recurring costs and use What-if to compare a possible purchase before deciding.",
                    "保留已分配的必要开支。检查经常性费用，并用 What-if 比较购买情景后再决定。",
                    "Lindungi dana keperluan dirancang. Semak kos berulang dan gunakan What-if untuk membandingkan pembelian.");
            }
        };
        return new Reply(r.text() + " " + guidance, r.title(), r.metrics(), r.bars(), r.links(), r.topic(), true);
    }

    private static Reply overview(Snapshot s, Tr t) {
        return new Reply(t.tr(
                "Recorded cash is " + rm(s.cashSen()) + ". After planned funds of " + rm(s.plannedSen()) + ", flexible funds are " + rm(s.flexibleSen()) + ". Expected income and unconfirmed drafts are not treated as current cash.",
                "已记录现金为 " + rm(s.cashSen()) + "，扣除计划资金 " + rm(s.plannedSen()) + " 后，可用资金为 " + rm(s.flexibleSen()) + "。预期收入及待审核草稿不计入当前现金。",
                "Tunai direkodkan " + rm(s.cashSen()) + ". Selepas dana dirancang " + rm(s.plannedSen()) + ", baki fleksibel ialah " + rm(s.flexibleSen()) + ". Pendapatan dijangka dan draf belum disahkan tidak dikira."),
                t.tr("Financial overview", "财务概览", "Ringkasan kewangan"),
                List.of(new Metric(t.tr("Current cash", "当前现金", "Tunai semasa"), s.cashSen()),
                        new Metric(t.tr("Flexible balance", "可用余额", "Baki fleksibel"), s.flexibleSen()),
                        new Metric(t.tr("Planned funds", "计划资金", "Dana dirancang"), s.plannedSen())),
                List.of(new Metric(t.tr("Planned", "计划资金", "Dirancang"), Math.max(0, s.plannedSen())),
                        new Metric(t.tr("Flexible", "可用资金", "Fleksibel"), Math.max(0, s.flexibleSen()))),
                List.of("reports", "plans"), "overview", true);
    }

    private static Reply spending(Snapshot s, Tr t) {
        LocalDate today = s.today();
        ReportMath.PeriodTotals current = ReportMath.monthTotals(s.recentRecords(), today, today);
        LocalDate previousMonth = today.withDayOfMonth(1).minusMonths(1);
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate previousEnd = previousMonth.plusDays(today.getDayOfMonth());   // Dart DateTime(y, m-1, day+1)
        ReportMath.PeriodTotals previous = ReportMath.totals(ReportMath.dated(s.recentRecords(), previousMonth,
                previousEnd.isBefore(monthStart) ? previousEnd : monthStart));
        boolean compare = current.count() > 0 && previous.count() > 0;
        String net = rm(current.expensesSen());
        String delta = rm(current.expensesSen() - previous.expensesSen());
        return new Reply(t.tr(
                "Recorded net expenses this month to date are " + net + ". " + (compare ? "Change against the same elapsed period last month: " + delta + "." : "There are not enough comparable records to establish a trend.") + " Only confirmed dated records are included.",
                "本月至今已记录净支出为 " + net + "。" + (compare ? "与上月同期相比变化 " + delta + "。" : "同期记录不足，无法确认趋势。") + " 仅统计已确认且有日期的记录。",
                "Perbelanjaan bersih bulan ini setakat hari ini ialah " + net + ". " + (compare ? "Perubahan berbanding tempoh sama bulan lepas: " + delta + "." : "Rekod setanding tidak mencukupi.") + " Hanya rekod disahkan dan bertarikh dikira."),
                t.tr("Spending comparison", "支出比较", "Perbandingan perbelanjaan"),
                List.of(new Metric(t.tr("Net expenses", "净支出", "Belanja bersih"), current.expensesSen()),
                        new Metric(t.tr("Income", "收入", "Pendapatan"), current.incomeSen())),
                compare ? List.of(new Metric(t.tr("Previous period", "上月同期", "Tempoh lalu"), previous.expensesSen()),
                        new Metric(t.tr("This period", "本月至今", "Tempoh ini"), current.expensesSen())) : List.of(),
                List.of("reports", "transactions"), "spending", true);
    }

    private static Reply goals(String q, String src, Snapshot s, Tr t) {
        List<FinancialPlan> queue = PlanRules.queue(s.plans());
        FinancialPlan p = queue.isEmpty() ? null : queue.getFirst();
        for (FinancialPlan item : s.plans()) {
            if (q.contains(item.name().toLowerCase(Locale.ROOT)) || src.endsWith(" · " + item.name())) {
                p = item;
                break;
            }
        }
        if (p == null) {
            return new Reply(t.tr("No active priority goal. You can review or create a plan in Plans.",
                    "目前没有活跃优先目标，可在 Plans 查看或建立目标。",
                    "Tiada matlamat keutamaan aktif. Semak atau cipta pelan."),
                    "", List.of(), List.of(), List.of("plans"), "goals", false);
        }
        long available = PlanRules.allocationLimit(p, s.plans(), s.flexibleSen());
        String remaining = rm(PlanRules.remaining(p));
        int pct = PlanRules.percent(p);
        return new Reply(t.tr(
                p.name() + " is " + pct + "% funded, with " + remaining + " remaining. Under the current priority order, " + rm(available) + " can be allocated from recorded flexible funds now. This is a preview, not a promise of completion.",
                p.name() + " 已完成 " + pct + "%，尚需 " + remaining + "。按当前优先顺序，现在可分配 " + rm(available) + "。这是估计，不保证目标达成。",
                p.name() + " telah dibiayai " + pct + "%, baki " + remaining + ". Mengikut keutamaan semasa, " + rm(available) + " boleh diperuntukkan kini. Ini bukan jaminan."),
                p.name(),
                List.of(new Metric(t.tr("Saved", "已储备", "Disimpan"), PlanRules.saved(p)),
                        new Metric(t.tr("Target", "目标", "Sasaran"), p.targetSen()),
                        new Metric(t.tr("Available allocation", "可分配", "Peruntukan tersedia"), available)),
                List.of(new Metric(t.tr("Saved", "已储备", "Disimpan"), PlanRules.saved(p)),
                        new Metric(t.tr("Target", "目标", "Sasaran"), p.targetSen())),
                List.of("plans", "simulator"), "goals", true);
    }

    private static Reply forecast(Snapshot s, Tr t) {
        int days = 30;
        ReportMath.Forecast f = ReportMath.forecast(s.recentRecords(), s.cashSen(), s.today(), days,
                ReportMath.roundDiv(s.monthlyIncomeSen() * days, 30), null);
        if (!f.available()) {
            return new Reply(t.tr(
                    "There is not enough dated spending history or forecast assumptions. Set income and outflows in Reports first.",
                    "有日期的支出记录或预测假设不足。请先在 Reports 设置收入与支出。",
                    "Rekod belanja bertarikh atau andaian tidak mencukupi. Tetapkan pendapatan dan aliran keluar dalam Reports."),
                    "", List.of(), List.of(), List.of("reports"), "forecast", false);
        }
        return new Reply(t.tr(
                "The " + days + "-day cash balance estimate is " + rm(f.expectedSen()) + ". The low and high scenarios vary outflows by ±15%. This is not a guaranteed balance.",
                days + " 天后的现金余额估计为 " + rm(f.expectedSen()) + "。高低情景采用支出 ±15% 变化，并非保证余额。",
                "Anggaran baki tunai " + days + " hari ialah " + rm(f.expectedSen()) + ". Senario rendah dan tinggi mengubah aliran keluar ±15%. Ini bukan jaminan."),
                t.tr("Cash forecast", "现金预测", "Ramalan tunai"),
                List.of(new Metric(t.tr("Low", "低值", "Rendah"), f.lowSen()),
                        new Metric(t.tr("High", "高值", "Tinggi"), f.highSen()),
                        new Metric(t.tr("Expected", "估计", "Jangkaan"), f.expectedSen())),
                List.of(), List.of("reports", "simulator"), "forecast", true);
    }

    private static Reply scenario(String question, String q, String src, String explicitAmount, Matcher sourceScenario,
                                  Snapshot s, Tr t) {
        String amountText = explicitAmount != null ? explicitAmount
                : question.chars().anyMatch(Character::isDigit) ? null
                : sourceScenario != null ? sourceScenario.group(2) : null;
        Long amount = parseAmount(amountText);
        String mode = Pattern.compile("recurring|subscription|langganan|订阅").matcher(q).find() ? "Recurring"
                : Pattern.compile("income|pendapatan|收入").matcher(q).find() ? "Income"
                : Pattern.compile("allocate|allocation|\\bplans\\b|分配|matlamat").matcher(q).find() ? "Plans"
                : Pattern.compile("spend|purchase|buy|belanja|消费|花费|购买").matcher(q).find() ? "Spending"
                : sourceScenario != null ? capitalize(sourceScenario.group(1)) : "Spending";
        long amountMatches = AMOUNT.matcher(question).results().count();
        boolean negative = Pattern.compile("(?:-\\s*RM|RM\\s*-)").matcher(question.toUpperCase(Locale.ROOT)).find();
        if (amountMatches > 1 || negative || amount == null || amount <= 0 || amount > 99_999_999) {
            return new Reply(t.tr(
                    "Enter one amount in RM, for example “What if I spend RM120?”. I will preview the effect, not record a purchase.",
                    "请输入一个 RM 金额，例如“如果我消费 RM120？”。我只模拟影响，不会记录消费。",
                    "Masukkan satu amaun dalam RM, contohnya “Jika saya belanja RM120?”. Ini simulasi sahaja."),
                    "", List.of(), List.of(), List.of("simulator"), "scenario", false);
        }
        ReportMath.Scenario r = ReportMath.simulate(mode, amount, s.cashSen(), s.plannedSen(), s.flexibleSen(), s.plans());
        long after = r.flexibleAfterEventSen();
        ReportMath.GoalImpact g = r.goals().isEmpty() ? null : r.goals().getFirst();
        for (ReportMath.GoalImpact impact : r.goals()) {
            String n = impact.name().toLowerCase(Locale.ROOT);
            if (q.contains(n) || src.toLowerCase(Locale.ROOT).contains(n)) {
                g = impact;
                break;
            }
        }
        List<Metric> metrics = new ArrayList<>(List.of(new Metric(t.tr("Before", "模拟前", "Sebelum"), r.beforeSen()),
                new Metric(t.tr("After event", "事件后", "Selepas"), after)));
        if (g != null) {
            metrics.add(new Metric(t.tr(g.name() + " · funding gap change", g.name() + " · 资金缺口变化",
                    g.name() + " · perubahan jurang"), g.additionalGapSen()));
        }
        return new Reply(t.tr(
                "This " + mode + " scenario changes estimated flexible funds from " + rm(r.beforeSen()) + " to " + rm(after) + " after the event. No records are changed.",
                "此 " + mode + " 情景下，事件后的可用资金估计从 " + rm(r.beforeSen()) + " 变为 " + rm(after) + "。不会修改任何记录。",
                "Senario " + mode + " mengubah anggaran baki fleksibel daripada " + rm(r.beforeSen()) + " kepada " + rm(after) + " selepas peristiwa. Tiada rekod diubah."),
                t.tr("Simulation impact", "模拟影响", "Kesan simulasi"), List.copyOf(metrics), List.of(),
                List.of("simulator", "plans"), "scenario", true);
    }

    /** RC6: "1,234.5" → 123450 sen; whole ringgit above 999,999 → null. */
    static Long parseAmount(String text) {
        if (text == null) {
            return null;
        }
        String[] parts = text.replace(",", "").split("\\.");
        long whole;
        try {
            whole = Long.parseLong(parts[0]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (whole > 999_999) {
            return null;
        }
        long fraction = parts.length == 2 ? Long.parseLong((parts[1] + "00").substring(0, 2)) : 0;
        return whole * 100 + fraction;
    }

    private static String capitalize(String s) {
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    private record Tr(String lang) {
        String tr(String en, String zh, String ms) {
            return switch (lang) {
                case "zh" -> zh;
                case "ms" -> ms;
                default -> en;
            };
        }
    }
}
