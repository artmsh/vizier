// Run with Lightpanda --wait-script-file against the fixture HUD server.
(() => {
  if (!document.querySelector("#great-people tbody tr")) return false;
  if (document.getElementById("hud-test-result")) return true;
  const result = document.createElement("pre");
  result.id = "hud-test-result";
  let checks = 0;
  const check = (value, message) => {
    if (!value) throw new Error(message);
    checks++;
  };
  const rows = id => [...document.querySelectorAll(`#${id} tbody tr`)];
  const text = id => document.getElementById(id).textContent;
  const filter = value => {
    const select = document.getElementById("resource-owner");
    select.value = value;
    select.dispatchEvent(new Event("change"));
  };
  const original = data;
  try {
    check(rows("improvements").length === 3, "Owned mines and quarries");
    check(text("improvements").includes("pillaged"), "Pillaged improvement status");
    check(text("n-improvements") === "3 owned · 1 worked", "Worked improvement count");
    check(text("n-great-people") === "4.5/turn", "Great Person rate total");
    check(rows("great-people").length === 3, "Zero-rate classes retained");
    check(text("n-strategic-resources") === "1 owned · 3 discovered", "Discovery counts include owned deposits");
    check(!document.querySelector("main").textContent.includes("Uranium"), "Locked resources hidden");
    filter("owned");
    check(rows("strategic-resources").length === 1 && text("strategic-resources").includes("ours"), "Owned filter");
    document.querySelector('#strategic-resources th[data-k="name"]').click();
    check(rows("strategic-resources").length === 1, "Sorting preserves ownership filter");
    filter("unclaimed");
    check(rows("strategic-resources").length === 1 && text("strategic-resources").includes("Horses"), "Unclaimed filter");
    filter("other");
    check(rows("strategic-resources").length === 1 && text("strategic-resources").includes("Other civilization"), "Foreign ownership filter");
    document.querySelector('#great-people th[data-k="per_turn"]').click();
    check(rows("great-people")[0].textContent.includes("Scientist"), "Points sort descending");
    document.querySelector('#great-people th[data-k="per_turn"]').click();
    check(rows("great-people")[0].textContent.includes("Prophet"), "Points sort ascending");
    data = {...original, great_people: original.great_people.map((r, i) => i ? r : {...r, per_turn: 4.5})};
    render();
    check(text("n-great-people") === "5.5/turn", "Snapshot refresh updates rates");
    check(document.getElementById("resource-owner").value === "other" && rows("strategic-resources").length === 1, "Snapshot refresh preserves filter");
    data = {...original, improvements: [], great_people: [], strategic_resources: []};
    render();
    check(text("improvements").includes("No owned mines or quarries"), "Empty improvements");
    check(text("great-people").includes("No Great Person classes"), "Empty Great Person classes");
    check(text("strategic-resources").includes("No strategic resource deposits"), "Empty discoveries");
    data = {...original, strategic_resources: [{...original.strategic_resources[0], name: '<img src=x onerror="alert(1)">'}]};
    filter("other");
    check(text("strategic-resources").includes("No deposits match"), "Empty ownership filter");
    filter("");
    check(!document.querySelector("#strategic-resources img") && text("strategic-resources").includes("<img"), "Resource names escaped");

    // UI/UX feature checks:
    // 1. Density toggle
    const btnDensity = document.getElementById("btn-density");
    check(btnDensity !== null, "btn-density exists");
    btnDensity.click();
    check(document.body.classList.contains("compact"), "Density toggle activates compact mode");
    btnDensity.click();
    check(!document.body.classList.contains("compact"), "Density toggle deactivates compact mode");

    // 2. Theme toggle
    const btnTheme = document.getElementById("btn-theme");
    check(btnTheme !== null, "btn-theme exists");
    btnTheme.click();
    check(document.documentElement.getAttribute("data-theme") === "dark", "Theme toggles to dark");
    btnTheme.click();
    check(document.documentElement.getAttribute("data-theme") === "light", "Theme toggles to light");
    btnTheme.click();
    check(!document.documentElement.hasAttribute("data-theme"), "Theme toggles to auto");

    // 3. Shortcuts modal
    const btnHelp = document.getElementById("btn-help");
    const modal = document.getElementById("shortcuts-modal");
    check(btnHelp && modal, "Shortcuts modal elements exist");
    btnHelp.click();
    check(modal.classList.contains("open"), "Shortcuts modal opens");
    modal.click();
    check(!modal.classList.contains("open"), "Shortcuts modal closes on backdrop click");

    // 4. Section Navigation
    const navLinks = document.querySelectorAll("#nav-bar a");
    check(navLinks.length === 9, "All 9 section navigation links present");

    // 5. City search filter
    const cityInput = document.getElementById("city-q");
    check(cityInput !== null, "City filter input exists");
    cityInput.value = "Atlantis";
    cityInput.dispatchEvent(new Event("input"));
    check(text("cities").includes("No cities found"), "City search filter empties table");
    cityInput.value = "";
    cityInput.dispatchEvent(new Event("input"));
    check(rows("cities").length === 1, "City search filter restores rows on clear");

    result.textContent = `PASS: ${checks} browser checks`;
  } catch (e) {
    result.textContent = `FAIL: ${e.message}`;
  } finally {
    data = original;
    filter("");
    render();
    document.body.append(result);
  }
  return true;
})()
