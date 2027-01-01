package cn.paperfly.workbench;

final class HomePresentation {
    enum Primary { LOADING,CONTINUE,OPEN,ACTIVATE,RETRY }
    final Primary primary;
    final boolean showWorkspace,showRecent,primaryOpening,recentOpening,actionsEnabled;
    private HomePresentation(Primary primary,boolean showWorkspace,boolean showRecent,boolean primaryOpening,boolean recentOpening,boolean actionsEnabled){
        this.primary=primary;this.showWorkspace=showWorkspace;this.showRecent=showRecent;this.primaryOpening=primaryOpening;this.recentOpening=recentOpening;this.actionsEnabled=actionsEnabled;
    }
    static HomePresentation create(boolean authorized,boolean loaded,boolean launching,boolean recentLoading,
                                   boolean hasCurrent,boolean autoImportRecentApps,String error){
        Primary primary=error!=null?Primary.RETRY:!loaded?Primary.LOADING:!authorized?Primary.ACTIVATE:hasCurrent?Primary.CONTINUE:Primary.OPEN;
        boolean available=loaded&&authorized&&error==null,actions=loaded&&error==null&&!launching;
        return new HomePresentation(primary,available,available&&(hasCurrent||!autoImportRecentApps),
                launching&&!recentLoading,launching&&recentLoading,actions);
    }
    boolean primaryEnabled(){return primary==Primary.RETRY||actionsEnabled;}
    boolean recentEnabled(){return showRecent&&actionsEnabled;}
    boolean connecting(){return primary==Primary.ACTIVATE;}
}
