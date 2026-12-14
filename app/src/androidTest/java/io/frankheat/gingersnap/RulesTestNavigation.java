package io.frankheat.gingersnap;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;

final class RulesTestNavigation {
    static void open(MainActivity activity, int option) {
        ((BottomNavigationView) activity.findViewById(R.id.navigation))
                .setSelectedItemId(R.id.nav_tools);
        TabLayout tabs = activity.findViewById(R.id.tool_tabs);
        for (int i = 0; i < tabs.getTabCount(); i++)
            if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.RULES) {
                tabs.getTabAt(i).select();
                activity.findViewById(option).performClick();
                return;
            }
        throw new AssertionError("Rules tool is not visible");
    }
}
