/*
 * Copyright (c) 2020. BoostTag E.I.R.L. Romell D.Z.
 * All rights reserved
 * porfile.romellfudi.com
 */
package com.romellfudi.ussdlibrary;

import android.accessibilityservice.AccessibilityService;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

import timber.log.Timber;

/**
 * AccessibilityService object for ussd dialogs on Android mobile Telcoms
 *
 * @author Romell Dominguez
 * @version 1.1.c 27/09/2018
 * @since 1.0.a
 */
public class USSDServiceKT extends AccessibilityService {

    private static AccessibilityEvent event;

    /**
     * Catch widget by Accessibility, when is showing at mobile display
     *
     * @param event AccessibilityEvent
     */
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        
        AccessibilityNodeInfo source = event.getSource();
        if (source == null) return;

        String pkgName = source.getPackageName() != null ? source.getPackageName().toString() : "null";
        String className = source.getClassName() != null ? source.getClassName().toString() : "null";
        Timber.v("AccessibilityEvent from %s: %s", pkgName, className);

        USSDController ussd = USSDController.INSTANCE;

            if (source == null || !isValidNode(source)) return;

            if (!isUSSDWidget(source) && !isPhoneApp(source)) {
                return;
            }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        try {
            if (root != null && isValidNode(root)) {
                String response = extractText(root);
                if (response.isEmpty()) return;

                Timber.d("USSD Event (Full Root): %s", response);
                
                if (LoginView(root, response) && notInputText(root)) {
                    Timber.v("USSD Event: Login/Dismiss button detected");
                    cancel(); // Dismiss with Cancel button
                    ussd.stopRunning();
                    ussd.callbackInvoke.over(response);
                } else if (problemView(root, response)) {
                    Timber.v("USSD Event: Problem/Error view detected");
                    cancel(); // Always dismiss errors with Cancel
                    ussd.callbackInvoke.over(response);
                } else {
                    if (ussd.getSendType()) {
                        if (ussd.getCallbackMessage() != null) {
                            ussd.getCallbackMessage().invoke(response);
                        }
                    } else {
                        ussd.callbackInvoke.responseInvoke(response);
                    }
                }
            } else {
                // Fallback to source if root is unavailable
                String response = extractText(source);
                if (response.isEmpty()) return;
                Timber.d("USSD Event (Source): %s", response);
            }
        } catch (Exception e) {
            Timber.e(e, "Error processing AccessibilityEvent: %s", e.getMessage());
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Exception ignored) {}
            }
            if (source != null) {
                try { source.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    private static boolean isValidNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        try {
            // A node is likely "not sealed" if it's already recycled or invalid
            // and accessing some properties like getChildCount or getClassName might throw if not careful
            // In modern Android, we can't easily check 'sealed' status directly via public API
            // but we can catch the exception if it's not sealed.
            node.getChildCount(); 
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private boolean isPhoneApp(AccessibilityNodeInfo node) {
        String pkg = node.getPackageName() != null ? node.getPackageName().toString() : "";
        return pkg.contains("com.android.phone") || pkg.contains("telephony");
    }

    private String extractText(AccessibilityNodeInfo node) {
        StringBuilder sb = new StringBuilder();
        collectText(node, sb);
        return sb.toString().trim();
    }

    private void collectText(AccessibilityNodeInfo node, StringBuilder sb) {
        if (node == null || !isValidNode(node)) return;
        if (node.getText() != null) {
            sb.append(node.getText()).append(" ");
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectText(child, sb);
                try { child.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    public static void send(String text) {
        USSDController ussd = USSDController.INSTANCE;
        USSDServiceKT service = ussd.getActiveService();
        if (service == null) {
            Timber.e("USSD Operation: Cannot send, service not connected");
            return;
        }
        
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null || !isValidNode(root)) {
            Timber.e("USSD Operation: Cannot send, root window is null or invalid");
            return;
        }

        try {
            Timber.d("USSD Operation: Typing '%s'", text);
            setTextIntoField(service, root, text);
            
            // Allow UI to update
            try { Thread.sleep(500); } catch (InterruptedException e) {} 
            
            // Re-get root for clicking
            AccessibilityNodeInfo liveRoot = service.getRootInActiveWindow();
            if (liveRoot != null && isValidNode(liveRoot)) {
                clickOnButton(liveRoot);
                try { liveRoot.recycle(); } catch (Exception ignored) {}
            } else {
                clickOnButton(root);
            }
        } finally {
            try { root.recycle(); } catch (Exception ignored) {}
        }
    }

    public static void cancel() {
        USSDController ussd = USSDController.INSTANCE;
        USSDServiceKT service = ussd.getActiveService();
        if (service == null) return;
        
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return;
        
        try {
            Timber.d("USSD Operation: Canceling (looking for Cancel button)");
            List<AccessibilityNodeInfo> clickable = new ArrayList<>();
            findNodesByClassStatic(root, "android.widget.Button", clickable);
            if (clickable.isEmpty()) {
                findClickableNodes(root, clickable);
            }
            
            boolean clicked = false;
            for (AccessibilityNodeInfo btn : clickable) {
                CharSequence text = btn.getText();
                if (text != null && text.toString().trim().toLowerCase().contains("cancel")) {
                    btn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    Timber.d("USSD Operation: Clicked Cancel button");
                    clicked = true;
                    break;
                }
            }
            
            // Fallback: click first button (usually Cancel)
            if (!clicked && !clickable.isEmpty()) {
                clickable.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK);
                Timber.d("USSD Operation: Clicked first button as cancel fallback");
            }
            
            for (AccessibilityNodeInfo b : clickable) {
                try { b.recycle(); } catch (Exception ignored) {}
            }
        } finally {
            try { root.recycle(); } catch (Exception ignored) {}
        }
    }

    private static boolean setTextIntoField(Context context, AccessibilityNodeInfo root, String data) {
        if (root == null || !isValidNode(root)) return false;
        
        List<AccessibilityNodeInfo> targets = new ArrayList<>();
        // Search specifically for EditText first (high reliability)
        findNodesByClassStatic(root, "android.widget.EditText", targets);
        
        // If no EditText, search for any editable node (fallback)
        if (targets.isEmpty()) {
            findEditableNodes(root, targets);
        }
        
        if (targets.isEmpty()) {
            Timber.w("USSD Operation: No input fields found");
            return false;
        }

        boolean success = false;
        for (AccessibilityNodeInfo node : targets) {
            if (isValidNode(node)) {
                try {
                    // Try focus as a courtesy
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    
                    Bundle arguments = new Bundle();
                    arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, data);
                    if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
                        Timber.d("USSD Operation: Set text via ACTION_SET_TEXT successful");
                        success = true;
                    } else {
                        // Action Paste fallback (sometimes works better on older/custom skins)
                        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (clipboard != null) {
                            ClipData clip = ClipData.newPlainText("ussd", data);
                            clipboard.setPrimaryClip(clip);
                            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                            if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                                Timber.d("USSD Operation: Set text via ACTION_PASTE successful");
                                success = true;
                            }
                        }
                    }
                } catch (Exception e) {
                    Timber.e(e, "USSD Operation: Error setting text");
                }
            }
            try { node.recycle(); } catch (Exception ignored) {}
        }
        return success;
    }

    private static void findEditableNodes(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out) {
        if (node == null || !isValidNode(node)) return;
        if (node.isEditable()) {
            out.add(AccessibilityNodeInfo.obtain(node));
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                findEditableNodes(child, out);
                try { child.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    private static void findNodesByClassStatic(AccessibilityNodeInfo node, String className, List<AccessibilityNodeInfo> out) {
        if (node == null || !isValidNode(node)) return;
        if (className.equals(node.getClassName())) {
            out.add(AccessibilityNodeInfo.obtain(node));
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                findNodesByClassStatic(child, className, out);
                try { child.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    protected static void clickOnButton(AccessibilityNodeInfo node) {
        if (node == null || !isValidNode(node)) return;
        
        List<AccessibilityNodeInfo> clickable = new ArrayList<>();
        // 1. Search for real Buttons (highest priority)
        findNodesByClassStatic(node, "android.widget.Button", clickable);
        
        // 2. Search for clickable TextViews (fallback)
        if (clickable.isEmpty()) {
            findClickableNodes(node, clickable);
        }
        
        if (clickable.isEmpty()) {
            Timber.w("USSD Operation: No clickable elements found");
            return;
        }

        Timber.v("USSD Operation: Analyzing %d clickable nodes", clickable.size());
        int targetIndex = -1;
        String[] keywords = {"send", "reply", "pay", "submit", "confirm", "proceed", "next", "continue", "ok", "yes", "accept"};
        
        for (int i = 0; i < clickable.size(); i++) {
            AccessibilityNodeInfo btn = clickable.get(i);
            CharSequence text = btn.getText();
            if (text != null) {
                String btnText = text.toString().trim().toLowerCase();
                Timber.v("USSD Operation: Clickable [%d] text: '%s'", i, btnText);
                for (String kw : keywords) {
                    if (btnText.equals(kw) || btnText.contains(kw)) {
                        targetIndex = i;
                        Timber.d("USSD Operation: Semantic match found: '%s' at index %d", kw, i);
                        break;
                    }
                }
            }
            if (targetIndex != -1) break;
        }

        // 3. Last-resort fallback: Prefer the LAST node (usually Send/OK) vs the FIRST (usually Cancel)
        if (targetIndex == -1 && clickable.size() > 1) {
            targetIndex = clickable.size() - 1;
            Timber.d("USSD Operation: Defaulting to LAST clickable node (index %d)", targetIndex);
        } else if (targetIndex == -1 && !clickable.isEmpty()) {
            targetIndex = 0;
            Timber.d("USSD Operation: Defaulting to ONLY clickable node");
        }

        if (targetIndex != -1) {
            try {
                if (clickable.get(targetIndex).performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Timber.i("USSD Operation: Click successful on index %d", targetIndex);
                } else {
                    Timber.w("USSD Operation: Click failed on index %d", targetIndex);
                }
            } catch (Exception e) {
                Timber.e(e, "USSD Operation: Click exception");
            }
        }

        for (AccessibilityNodeInfo b : clickable) {
            try { b.recycle(); } catch (Exception ignored) {}
        }
    }

    private static void findClickableNodes(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> out) {
        if (node == null || !isValidNode(node)) return;
        
        String cls = node.getClassName() != null ? node.getClassName().toString() : "";
        if (node.isClickable() && (cls.contains("Button") || cls.contains("TextView") || cls.contains("Action"))) {
            out.add(AccessibilityNodeInfo.obtain(node));
        }
        
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                findClickableNodes(child, out);
                try { child.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    private boolean isUSSDWidget(AccessibilityNodeInfo node) {
        if (node == null) return false;
        String className = node.getClassName() != null ? node.getClassName().toString() : "";
        return className.contains("AlertDialog") || className.contains("Dialog") || className.contains("AmigoAlertDialog");
    }

    private boolean LoginView(AccessibilityNodeInfo node, String text) {
        List<String> logins = USSDController.INSTANCE.getMap().get(USSDController.KEY_LOGIN);
        if (logins == null || text == null) return false;
        for (String key : logins) {
            if (text.toLowerCase().contains(key.toLowerCase())) return true;
        }
        return false;
    }

    private boolean problemView(AccessibilityNodeInfo node, String text) {
        List<String> errors = USSDController.INSTANCE.getMap().get(USSDController.KEY_ERROR);
        if (errors == null || text == null) return false;
        for (String key : errors) {
            if (text.toLowerCase().contains(key.toLowerCase())) return true;
        }
        return false;
    }

    private boolean notInputText(AccessibilityNodeInfo node) {
        List<AccessibilityNodeInfo> editTexts = new ArrayList<>();
        findNodesByClassStatic(node, "android.widget.EditText", editTexts);
        boolean isEmpty = editTexts.isEmpty();
        for (AccessibilityNodeInfo n : editTexts) n.recycle();
        return isEmpty;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Timber.d("onServiceConnected - registering with controller");
        USSDController.INSTANCE.registerService(this);
    }

    @Override
    public void onInterrupt() {
        Timber.d("onInterrupt");
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Timber.d("onDestroy - unregistering from controller");
        USSDController.INSTANCE.unregisterService();
    }
}
