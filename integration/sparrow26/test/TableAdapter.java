package com.rigol.scope.adapters;

import java.util.ArrayList;

/** Host test double for the .26 call signatures. Never packaged. */
public final class TableAdapter {
    public ArrayList<ArrayList<String>> data;
    public int refreshes;
    public void setData(ArrayList<ArrayList<String>> data) { this.data = data; }
    public void notifyDataSetChanged() { refreshes++; }
}
