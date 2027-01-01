package cn.paperfly.workbench;

final class EntryPresentation {
    private EntryPresentation(){}
    static boolean showTagline(boolean waitingRoot,int heightDp){
        // Reserve room for the icon, scaled text and a full cancel button at double font size.
        return !waitingRoot||heightDp>=240;
    }

    static boolean hideHome(boolean autoPending,boolean fallbackReady,boolean routingStage,boolean serviceReady,
                            boolean activating){
        return routingStage||autoPending&&(!fallbackReady||serviceReady||activating);
    }
}
