package app.forapk.adclose;

import android.graphics.Rect;
import android.os.Build;
import android.view.accessibility.AccessibilityNodeInfo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class AdDetector {
    static final int DISMISS = AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.getId();
    static final int CLICK = AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.getId();

    private static final int MAX_NODES = 450;
    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");
    private static final Pattern AD_PANEL = Pattern.compile(
            "(^|_)(interstitial|rewarded|sponsored_panel|ad_view|ad_overlay|ad_dialog|"
                    + "ad_panel|ad_container|ad_activity|fullscreen_ad|mraid|ad_webview|ad_endcard|ad_end_card|playable_ad)(_|$)");
    private static final Pattern AD_SDK = Pattern.compile(
            "com\\.google\\.android\\.gms\\.ads\\.adactivity|com\\.applovin\\..*fullscreen|"
                    + "com\\.unity3d\\.ads\\..*adunit|ironsource\\..*interstitial|"
                    + "[.$](interstitial(ad)?|rewarded(ad)?|fullscreenad|playablead)(activity|dialog)$");
    private static final Pattern DISCLOSURE = Pattern.compile(
            "^(ad|ads|advertisement|sponsored|promoted|adchoices|why this ad|광고|스폰서|广告|廣告|広告)([ .·:：].{0,42})?$");
    private static final Pattern AD_DISCLOSURE_ID = Pattern.compile(
            "(^|_)(ad_choices|adchoices|ad_attribution|ad_disclosure)(_|$)");
    private static final Pattern STORE = Pattern.compile(
            "^([0-5][.,][0-9]\\s*★?\\s*)?(google play( 스토어)?|app store|galaxy store|앱 스토어|갤럭시 스토어)$");
    private static final Pattern CTA = Pattern.compile(
            "^(install|install now|download|download now|learn more|shop now|open app|"
                    + "설치(하기)?|다운로드(하기)?|자세히 알아보기|자세히 보기|앱 열기)$");
    private static final Pattern WAIT = Pattern.compile(
            "((skip|close|reward|건너뛰기|닫기|보상).{0,16}(in\\s+\\d|\\d\\s*(s(ec)?\\b|초)))"
                    + "|(\\d{1,3}\\s*(초 후|seconds? left))");
    private static final Pattern REWARD = Pattern.compile(
            "rewarded|watch.{0,16}(reward|earn)|lose.{0,12}reward|"
                    + "보상형|시청.{0,18}보상|보상.{0,18}(시청|받을|포기)");
    private static final Pattern CLOSE_ID = Pattern.compile(
            "(^|_)(close|dismiss|endcard_close)(_|$)");
    private static final Pattern AD_CLOSE_ID = Pattern.compile(
            "(^|_)(ad_close|close_ad|interstitial_close|endcard_close|end_card_close|mraid_close)(_|$)");
    private static final Pattern EXPLICIT = Pattern.compile(
            "^(close (the |this )?(ad|advertisement)|dismiss (the |this )?(ad|advertisement)|"
                    + "광고 닫기|광고 종료|광고를 닫기|광고창 닫기|広告を閉じる|关闭广告|關閉廣告)$");
    private static final Pattern GENERIC = Pattern.compile(
            "^(close|close button|dismiss|닫기|닫기 버튼|閉じる|关闭|關閉)$");
    private static final Pattern ADVANCE = Pattern.compile(
            "(^|.* )(skip to|go to|continue to) (the )?(playable|end card|endcard|next ad|video).*"
                    + "|(플레이어블|미니게임|다음 광고).{0,16}(이동|건너뛰기|넘어가기).*");
    private static final Pattern ADVANCE_ID = Pattern.compile(
            "(^|_)(skip_to_playable|skip_to_end_card|skip_to_endcard|playable_skip|playable_cta)(_|$)");
    private static final Pattern SKIP_LABEL = Pattern.compile(
            "^(skip|skip (the |this )?(ad|advertisement)|광고(를)? (건너뛰기|스킵)|건너뛰기|스킵)$");
    private static final Pattern SKIP_ID = Pattern.compile(
            "(^|_)(skip_button|skip_btn|skip_ad|skip_ad_button|ad_skip|video_skip)(_|$)|^skip$");
    private static final Pattern SKIP_ICON = Pattern.compile("^(⏭|⏩|⏵[|❘]|[▷▹▶►]\\s*[|❘│])$");
    private static final Pattern SYMBOL = Pattern.compile("^[x×✕✖✗☓╳]$");

    static final class Candidate {
        final AccessibilityNodeInfo node;
        final int action;
        final String key;
        final boolean automatic;
        final int score;

        Candidate(AccessibilityNodeInfo node, int action, String key, boolean automatic, int score) {
            this.node = node;
            this.action = action;
            this.key = key;
            this.automatic = automatic;
            this.score = score;
        }
    }

    static final class Analysis implements AutoCloseable {
        final int window;
        final String app;
        final List<Candidate> candidates = new ArrayList<>();
        boolean adVisible;
        boolean adEvidence;
        boolean waitingOrRewarded;
        private final List<Node> nodes = new ArrayList<>();

        Analysis(int window, String app) {
            this.window = window;
            this.app = app;
        }

        @Override
        public void close() {
            for (Node entry : nodes) {
                entry.node.recycle();
            }
        }
    }

    private static final class Node {
        final AccessibilityNodeInfo node;
        final Node parent;
        final Rect bounds = new Rect();
        final String id;
        final String resource;
        final String kind;
        final String text;
        final String description;
        final String tooltip;
        final int depth;
        final int action;
        boolean advancesAd;
        boolean installAction;
        boolean explicitClose;
        boolean namedClose;
        boolean closeIcon;
        boolean adCloseId;
        boolean skipLabel;
        boolean skipId;
        boolean skipIcon;

        Node(AccessibilityNodeInfo node, Node parent) {
            this.node = node;
            this.parent = parent;
            node.getBoundsInScreen(bounds);
            id = normalize(CAMEL_BOUNDARY.matcher(string(node.getViewIdResourceName())).replaceAll("$1_$2"));
            resource = id.substring(id.lastIndexOf('/') + 1);
            kind = normalize(node.getClassName());
            boolean readsLabel = !node.isEditable() && !node.isPassword();
            text = readsLabel ? normalizeLabel(node.getText()) : "";
            description = readsLabel ? normalizeLabel(node.getContentDescription()) : "";
            tooltip = readsLabel && Build.VERSION.SDK_INT >= 28 ? normalizeLabel(node.getTooltipText()) : "";
            depth = parent == null ? 0 : parent.depth + 1;
            action = action(node);
            advancesAd = matches(ADVANCE) || ADVANCE_ID.matcher(resource).find();
            installAction = matches(CTA);
            explicitClose = matches(EXPLICIT);
            namedClose = matches(GENERIC) || CLOSE_ID.matcher(resource).find();
            closeIcon = matches(SYMBOL);
            adCloseId = AD_CLOSE_ID.matcher(resource).find();
            skipLabel = matches(SKIP_LABEL);
            skipId = SKIP_ID.matcher(resource).find();
            skipIcon = matches(SKIP_ICON);
        }

        boolean matches(Pattern pattern) {
            return pattern.matcher(text).matches() || pattern.matcher(description).matches()
                    || pattern.matcher(tooltip).matches();
        }
    }

    Analysis scan(AccessibilityNodeInfo root, Rect windowBounds, String windowClass,
                  float density, boolean recentAd) {
        Analysis result = new Analysis(root.getWindowId(), string(root.getPackageName()));
        Node first = new Node(root, null);
        result.nodes.add(first);
        scanTree(result.nodes, first);
        List<Node> panels = new ArrayList<>();
        List<Node> disclosures = new ArrayList<>();
        List<Node> callsToAction = new ArrayList<>();
        List<Node> storeBadges = new ArrayList<>();
        boolean knownAdWindow = AD_SDK.matcher(normalize(windowClass)).find();
        boolean playableStage = false;
        boolean waiting = false;
        boolean reward = REWARD.matcher(normalize(windowClass)).find();
        for (Node entry : result.nodes) {
            boolean visible = entry.node.isVisibleToUser() && !entry.bounds.isEmpty();
            if (!visible) continue;
            if (largePanel(entry.bounds, windowBounds)
                    && (AD_PANEL.matcher(entry.resource).find()
                    || AD_SDK.matcher(entry.kind).find())) {
                panels.add(entry);
            }
            if (entry.matches(DISCLOSURE) || AD_DISCLOSURE_ID.matcher(entry.resource).find()) {
                disclosures.add(entry);
            }
            if (entry.matches(CTA)) callsToAction.add(entry);
            if (entry.matches(STORE)) storeBadges.add(entry);
            playableStage |= entry.advancesAd;
            if (entry.action == 0) forwardButtonLabel(entry, density);
            waiting |= WAIT.matcher(entry.text).find() || WAIT.matcher(entry.description).find();
            reward |= REWARD.matcher(entry.resource).find() || REWARD.matcher(entry.text).find()
                    || REWARD.matcher(entry.description).find();
        }

        boolean installCard = false;
        for (Node badge : storeBadges) {
            if (closeTo(badge, callsToAction)) {
                installCard = true;
                break;
            }
        }
        boolean playableAd = playableStage && !callsToAction.isEmpty();
        result.adEvidence = knownAdWindow || !panels.isEmpty() || playableAd || installCard
                || ((!disclosures.isEmpty() || waiting) && !callsToAction.isEmpty());
        boolean continuingAd = recentAd && (!callsToAction.isEmpty() || playableStage || waiting);
        result.adVisible = result.adEvidence || continuingAd;
        result.waitingOrRewarded = waiting || reward;

        for (Node entry : result.nodes) {
            if (entry.advancesAd || entry.installAction) continue;
            if (!entry.node.isVisibleToUser() || !entry.node.isEnabled()
                    || entry.node.isEditable() || entry.bounds.isEmpty()) continue;
            Node panel = containingPanel(entry, panels);
            Rect scope = panel == null ? windowBounds : panel.bounds;
            boolean adButton = entry.explicitClose;
            boolean corner = inTopCorner(entry.bounds, scope, density,
                    adButton || entry.namedClose || entry.skipLabel);
            boolean named = entry.namedClose;
            boolean symbol = entry.closeIcon;
            boolean supported = panel != null || knownAdWindow;
            boolean disclosure = closeTo(entry, disclosures);
            boolean labeledPanel = disclosure && closeTo(entry, callsToAction);
            int action = entry.action;
            boolean identifiedAdClose = entry.adCloseId && !callsToAction.isEmpty();
            boolean outsideCardClose = corner && (adButton || named)
                    && (installCard || (result.adEvidence && !callsToAction.isEmpty()));
            boolean nearbyAd = labeledPanel || playableAd || continuingAd || identifiedAdClose || outsideCardClose;
            boolean skip = action == CLICK && corner && (supported || nearbyAd)
                    && (entry.skipLabel || entry.skipId || entry.skipIcon);
            if (action == 0 || (!supported && !(nearbyAd && corner))) continue;

            boolean dismiss = action == DISMISS && (supported || labeledPanel || adButton);
            boolean regularClose = named && (supported || nearbyAd)
                    && (corner || (supported && entry.bounds.height() <= 60 * density));
            boolean iconClose = symbol && corner && (supported || nearbyAd);
            if (!adButton && !dismiss && !regularClose && !iconClose && !skip) continue;
            int score = (knownAdWindow ? 30 : 0) + (panel != null ? 28 : 0);
            score += labeledPanel ? 18 : 0;
            score += identifiedAdClose ? 24 : 0;
            score += adButton ? 36 : 0;
            score += dismiss ? 35 : 0;
            score += regularClose ? 20 : 0;
            score += skip && (entry.skipLabel || entry.skipId) ? 10 : 0;
            score += corner ? 8 : 0;
            boolean automatic = !waiting && !reward
                    && ((adButton && (supported || nearbyAd))
                    || (supported && (dismiss || (regularClose && corner)))
                    || (identifiedAdClose && regularClose && corner)
                    || (outsideCardClose && installCard && regularClose)
                    || (skip && (entry.skipLabel || (entry.skipId && supported))));
            result.candidates.add(new Candidate(entry.node, action, identity(result.app, entry, action),
                    automatic, score));
        }
        result.adVisible |= !result.candidates.isEmpty();
        result.candidates.sort(Comparator.comparingInt((Candidate item) -> item.score).reversed());
        return result;
    }

    private static void forwardButtonLabel(Node entry, float density) {
        for (Node parent = entry.parent; parent != null; parent = parent.parent) {
            if (parent.action == 0) continue;
            if (parent.action == CLICK) {
                parent.advancesAd |= entry.advancesAd;
                parent.installAction |= entry.installAction;
                if (parent.bounds.contains(entry.bounds) && parent.bounds.width() <= 120 * density
                        && parent.bounds.height() <= 76 * density) {
                    parent.explicitClose |= entry.explicitClose;
                    parent.namedClose |= entry.namedClose;
                    parent.closeIcon |= entry.closeIcon;
                    parent.adCloseId |= entry.adCloseId;
                    parent.skipLabel |= entry.skipLabel;
                    parent.skipId |= entry.skipId;
                    parent.skipIcon |= entry.skipIcon;
                }
            }
            return;
        }
    }

    private static void scanTree(List<Node> nodes, Node first) {
        ArrayDeque<Node> queue = new ArrayDeque<>();
        queue.add(first);
        while (!queue.isEmpty() && nodes.size() < MAX_NODES) {
            Node parent = queue.removeFirst();
            for (int i = 0; i < parent.node.getChildCount() && nodes.size() < MAX_NODES; i++) {
                AccessibilityNodeInfo child = parent.node.getChild(i);
                if (child == null) continue;
                Node entry = new Node(child, parent);
                nodes.add(entry);
                queue.addLast(entry);
            }
        }
    }

    private static boolean largePanel(Rect box, Rect window) {
        return box.width() >= window.width() * 0.60 && box.height() >= window.height() * 0.43;
    }

    private static Node containingPanel(Node entry, List<Node> panels) {
        Node result = null;
        for (Node panel : panels) {
            if ((panel == entry || isAncestor(panel, entry))
                    && (result == null || panel.depth > result.depth)) result = panel;
        }
        return result;
    }

    private static boolean isAncestor(Node parent, Node entry) {
        for (Node current = entry.parent; current != null; current = current.parent) {
            if (current == parent) return true;
        }
        return false;
    }

    private static boolean closeTo(Node entry, List<Node> signals) {
        Node common = entry.parent;
        for (int i = 0; common != null && i < 3; i++, common = common.parent) {
            for (Node signal : signals) {
                if (isAncestor(common, signal) && signal.depth - common.depth <= 4) return true;
            }
        }
        return false;
    }

    private static boolean inTopCorner(Rect button, Rect scope, float density, boolean named) {
        if (button.width() > (named ? 120 : 76) * density || button.height() > 76 * density) {
            return false;
        }
        float fromLeft = Math.abs(button.centerX() - scope.left);
        float fromRight = Math.abs(scope.right - button.centerX());
        return Math.min(fromLeft, fromRight) <= Math.min(scope.width() * 0.24f, 95 * density)
                && Math.abs(button.centerY() - scope.top) <= 112 * density;
    }

    private static int action(AccessibilityNodeInfo node) {
        List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
        if (actions.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)) return DISMISS;
        if (actions.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
            return CLICK;
        }
        return 0;
    }

    private static String identity(String app, Node entry, int action) {
        StringBuilder signature = new StringBuilder(app).append('|').append(action);
        for (Node current = entry; current != null && entry.depth - current.depth < 4;
             current = current.parent) {
            signature.append('|').append(current.id).append(':').append(current.kind);
        }
        if (entry.id.isEmpty()) {
            char labelType = entry.explicitClose ? 'A' : entry.matches(GENERIC) ? 'C'
                    : entry.closeIcon ? 'X' : entry.skipLabel || entry.skipIcon ? 'S' : 'D';
            signature.append('|').append(labelType);
        }

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(signature.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(24);
            for (int i = 0; i < 12; i++) {
                int value = digest[i] & 0xff;
                result.append(Character.forDigit(value >>> 4, 16));
                result.append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private static String normalizeLabel(CharSequence value) {
        if (value == null || value.length() > 180) return "";
        return normalize(value.toString().replace("\u200e", "").replace("\u200f", "").replace("\ufe0f", ""));
    }

    private static String normalize(CharSequence value) {
        return string(value).trim().toLowerCase(Locale.ROOT);
    }

    private static String string(CharSequence value) {
        return value == null ? "" : value.toString();
    }
}
