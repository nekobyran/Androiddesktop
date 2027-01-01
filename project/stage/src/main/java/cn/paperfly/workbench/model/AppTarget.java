package cn.paperfly.workbench.model;

import java.util.Objects;

/** Persisted launch identity. Android task/display IDs belong only to a live session. */
public final class AppTarget {
    public final String id;
    public final String component;
    public final String packageName;
    public final int userId;

    public AppTarget(String component) {
        this(null,component,0);
    }
    public AppTarget(String component,int userId) {
        this(null,component,userId);
    }
    public AppTarget(String id,String component) {
        this(id,component,0);
    }
    public AppTarget(String id,String component,int userId) {
        Objects.requireNonNull(component, "component");
        if(userId<0)throw new IllegalArgumentException("Invalid app user");
        int slash = component.indexOf('/');
        if (slash <= 0 || slash == component.length() - 1 || component.indexOf('/', slash + 1) >= 0
                || component.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("Invalid app component");
        packageName = component.substring(0, slash);
        String activity = component.substring(slash + 1);
        this.component = packageName + "/" + (activity.startsWith(".") ? packageName + activity : activity);
        this.userId=userId;
        String defaultId=userId==0?this.component:"user:"+userId+":"+this.component;
        this.id=id==null?defaultId:id;
        if(!this.id.equals(defaultId)&&!this.id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw new IllegalArgumentException("Invalid window identity");
    }

    public String launchKey(){return userId+":"+component;}
    public boolean additionalInstance(){return !id.equals(userId==0?component:"user:"+userId+":"+component);}

    @Override public boolean equals(Object other) {
        return other instanceof AppTarget && id.equals(((AppTarget) other).id)
                &&component.equals(((AppTarget) other).component)&&userId==((AppTarget) other).userId;
    }
    @Override public int hashCode() { return 31*id.hashCode()+userId; }
}
